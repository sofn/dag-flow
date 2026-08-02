package com.lesofn.dagflow.springcloud.circuitbreaker

import com.lesofn.dagflow.api.context.DagFlowContext
import io.github.resilience4j.bulkhead.BulkheadRegistry
import io.github.resilience4j.bulkhead.ThreadPoolBulkheadRegistry
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry
import io.github.resilience4j.timelimiter.TimeLimiterConfig
import io.github.resilience4j.timelimiter.TimeLimiterRegistry
import org.springframework.cloud.circuitbreaker.resilience4j.Resilience4JConfigBuilder
import org.springframework.cloud.circuitbreaker.resilience4j.Resilience4JConfigurationProperties
import org.springframework.cloud.circuitbreaker.resilience4j.Resilience4JCircuitBreakerFactory
import org.springframework.cloud.circuitbreaker.resilience4j.Resilience4jBulkheadProvider
import org.springframework.cloud.client.circuitbreaker.CircuitBreaker
import spock.lang.Specification

import java.time.Duration
import java.util.concurrent.ExecutionException
import java.util.function.Function
import java.util.function.Supplier

/**
 * Spring Cloud Circuit Breaker integration tests (using Resilience4j implementation).
 */
class SpringCloudCircuitBreakerDagSpec extends Specification {

    static class SimpleContext extends DagFlowContext {
        String name
    }

    private static CircuitBreaker createCircuitBreaker(String name, Closure<CircuitBreakerConfig> configClosure = { CircuitBreakerConfig.ofDefaults() }) {
        def cbRegistry = CircuitBreakerRegistry.ofDefaults()
        def tlRegistry = TimeLimiterRegistry.ofDefaults()
        def tpRegistry = ThreadPoolBulkheadRegistry.ofDefaults()
        def bhRegistry = BulkheadRegistry.ofDefaults()
        def props = new Resilience4JConfigurationProperties()
        def bulkheadProvider = new Resilience4jBulkheadProvider(tpRegistry, bhRegistry, props)
        def factory = new Resilience4JCircuitBreakerFactory(cbRegistry, tlRegistry, bulkheadProvider)

        def cbConfig = configClosure.call()
        def tlConfig = TimeLimiterConfig.custom()
                .timeoutDuration(Duration.ofSeconds(5))
                .cancelRunningFuture(true)
                .build()
        factory.configureDefault({ id ->
            new Resilience4JConfigBuilder(id)
                    .circuitBreakerConfig(cbConfig)
                    .timeLimiterConfig(tlConfig)
                    .build()
        } as Function<String, Resilience4JConfigBuilder.Resilience4JCircuitBreakerConfiguration>)
        return factory.create(name)
    }

    def "normal execution through circuit breaker"() {
        given:
        def ctx = new SimpleContext(name: "cb-normal")
        def cb = createCircuitBreaker("cb-normal")
        def command = new SpringCloudCircuitBreakerCommand<SimpleContext, String>({ c -> "hello_scc" })
                .withCircuitBreaker(cb)

        when:
        def runner = new SpringCloudCircuitBreakerJobBuilder<SimpleContext>()
                .addCircuitBreakerNode("cbNode", command)
                .run(ctx)

        then:
        runner.getResult("cbNode") == "hello_scc"
    }

    def "circuit breaker opens and fallback is used"() {
        given:
        def ctx = new SimpleContext(name: "cb-open")
        def cb = createCircuitBreaker("cb-open", {
            CircuitBreakerConfig.custom()
                    .failureRateThreshold(50)
                    .slidingWindowSize(2)
                    .minimumNumberOfCalls(2)
                    .permittedNumberOfCallsInHalfOpenState(1)
                    .waitDurationInOpenState(Duration.ofMinutes(1))
                    .build()
        })

        // Pre-open the circuit by failing twice
        2.times {
            try {
                cb.run({ -> throw new RuntimeException("fail") } as Supplier<String>,
                        { e -> throw new RuntimeException(e) } as Function<Throwable, String>)
            } catch (ignored) {
            }
        }

        def command = new SpringCloudCircuitBreakerCommand<SimpleContext, String>({ c -> "should_not_run" })
                .withCircuitBreaker(cb)
                .withFallback({ e -> "fallback_value" })

        when:
        def runner = new SpringCloudCircuitBreakerJobBuilder<SimpleContext>()
                .addCircuitBreakerNode("cbNode", command)
                .run(ctx)

        then:
        runner.getResult("cbNode") == "fallback_value"
    }

    def "circuit breaker opens without fallback"() {
        given:
        def ctx = new SimpleContext(name: "cb-open-no-fallback")
        def cb = createCircuitBreaker("cb-open-no-fallback", {
            CircuitBreakerConfig.custom()
                    .failureRateThreshold(50)
                    .slidingWindowSize(2)
                    .minimumNumberOfCalls(2)
                    .permittedNumberOfCallsInHalfOpenState(1)
                    .waitDurationInOpenState(Duration.ofMinutes(1))
                    .build()
        })

        2.times {
            try {
                cb.run({ -> throw new RuntimeException("fail") } as Supplier<String>,
                        { e -> throw new RuntimeException(e) } as Function<Throwable, String>)
            } catch (ignored) {
            }
        }

        def command = new SpringCloudCircuitBreakerCommand<SimpleContext, String>({ c -> "should_not_run" })
                .withCircuitBreaker(cb)

        when:
        new SpringCloudCircuitBreakerJobBuilder<SimpleContext>()
                .addCircuitBreakerNode("cbNode", command)
                .run(ctx)

        then:
        thrown(ExecutionException)
    }

    def "circuit breaker node with DAG dependencies"() {
        given:
        def ctx = new SimpleContext(name: "cb-dag")
        def cb = createCircuitBreaker("cb-dag")
        def upstream = new SpringCloudCircuitBreakerCommand<SimpleContext, String>({ c -> "upstream_result" })
                .withCircuitBreaker(cb)
        def downstream = new SpringCloudCircuitBreakerCommand<SimpleContext, String>({ c -> "downstream_result" })
                .withCircuitBreaker(cb)

        when:
        def runner = new SpringCloudCircuitBreakerJobBuilder<SimpleContext>()
                .addCircuitBreakerNode("upstream", upstream)
                .addCircuitBreakerNode("downstream", downstream).depend("upstream")
                .run(ctx)

        then:
        runner.getResult("upstream") == "upstream_result"
        runner.getResult("downstream") == "downstream_result"
    }

    def "multiple circuit breaker nodes with independent circuit breakers"() {
        given:
        def ctx = new SimpleContext(name: "cb-multi")
        def cbA = createCircuitBreaker("cb-a", {
            CircuitBreakerConfig.custom()
                    .failureRateThreshold(50)
                    .slidingWindowSize(2)
                    .minimumNumberOfCalls(2)
                    .permittedNumberOfCallsInHalfOpenState(1)
                    .waitDurationInOpenState(Duration.ofMinutes(1))
                    .build()
        })
        def cbB = createCircuitBreaker("cb-b")

        // Pre-open cb-a
        2.times {
            try {
                cbA.run({ -> throw new RuntimeException("fail") } as Supplier<String>,
                        { e -> throw new RuntimeException(e) } as Function<Throwable, String>)
            } catch (ignored) {
            }
        }

        def nodeA = new SpringCloudCircuitBreakerCommand<SimpleContext, String>({ c -> "a" })
                .withCircuitBreaker(cbA)
                .withFallback({ e -> "a_fallback" })
        def nodeB = new SpringCloudCircuitBreakerCommand<SimpleContext, String>({ c -> "b" })
                .withCircuitBreaker(cbB)

        when:
        def runner = new SpringCloudCircuitBreakerJobBuilder<SimpleContext>()
                .addCircuitBreakerNode("nodeA", nodeA)
                .addCircuitBreakerNode("nodeB", nodeB).depend("nodeA")
                .run(ctx)

        then:
        runner.getResult("nodeA") == "a_fallback"
        runner.getResult("nodeB") == "b"
    }

    def "fallback is invoked on business exception"() {
        given:
        def ctx = new SimpleContext(name: "cb-fallback-exception")
        def cb = createCircuitBreaker("cb-fallback-exception")
        def command = new SpringCloudCircuitBreakerCommand<SimpleContext, String>({ c -> throw new RuntimeException("boom") })
                .withCircuitBreaker(cb)
                .withFallback({ e -> "recovered" })

        when:
        def runner = new SpringCloudCircuitBreakerJobBuilder<SimpleContext>()
                .addCircuitBreakerNode("cbNode", command)
                .run(ctx)

        then:
        runner.getResult("cbNode") == "recovered"
    }
}
