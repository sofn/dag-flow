package com.lesofn.dagflow.examples;

import com.alibaba.csp.sentinel.slots.block.RuleConstant;
import com.alibaba.csp.sentinel.slots.block.flow.FlowRule;
import com.alibaba.csp.sentinel.slots.block.flow.FlowRuleManager;
import com.lesofn.dagflow.api.context.DagFlowContext;
import com.lesofn.dagflow.resilience4j.Resilience4jCommand;
import com.lesofn.dagflow.resilience4j.Resilience4jJobBuilder;
import com.lesofn.dagflow.sentinel.SentinelCommand;
import com.lesofn.dagflow.sentinel.SentinelJobBuilder;
import com.lesofn.dagflow.springcloud.circuitbreaker.SpringCloudCircuitBreakerCommand;
import com.lesofn.dagflow.springcloud.circuitbreaker.SpringCloudCircuitBreakerJobBuilder;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import io.github.resilience4j.timelimiter.TimeLimiter;
import io.github.resilience4j.timelimiter.TimeLimiterConfig;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * 容错示例：Resilience4j、Sentinel、Spring Cloud Circuit Breaker
 * <p>
 * 分别用三种方式保护一个“不稳定”的下游调用，并展示 fallback 结果。
 */
public class ResilienceExample {

    public static class ResilienceContext extends DagFlowContext {
    }

    public static class SimpleCircuitBreaker implements org.springframework.cloud.client.circuitbreaker.CircuitBreaker {
        private final String name;

        SimpleCircuitBreaker(String name) {
            this.name = name;
        }

        @Override
        public <T> T run(Supplier<T> toRun, Function<Throwable, T> fallback) {
            try {
                return toRun.get();
            } catch (Throwable t) {
                if (fallback != null) {
                    return fallback.apply(t);
                }
                throw t instanceof RuntimeException ? (RuntimeException) t : new RuntimeException(t);
            }
        }
    }

    public static void main(String[] args) throws Exception {
        System.out.println("[Resilience] === Resilience4j (CircuitBreaker + Retry + TimeLimiter) ===");
        resilience4jExample();

        System.out.println("\n[Resilience] === Sentinel (flow control + fallback) ===");
        sentinelExample();

        System.out.println("\n[Resilience] === Spring Cloud Circuit Breaker (manual fallback) ===");
        springCloudCbExample();
    }

    private static void resilience4jExample() throws Exception {
        CircuitBreaker cb = CircuitBreaker.ofDefaults("demo");
        Retry retry = Retry.of("demo", RetryConfig.custom()
                .maxAttempts(3)
                .waitDuration(Duration.ofMillis(10))
                .build());
        ScheduledExecutorService timeLimiterExecutor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "time-limiter");
            t.setDaemon(true);
            return t;
        });
        TimeLimiter tl = TimeLimiter.of("demo", TimeLimiterConfig.custom()
                .timeoutDuration(Duration.ofMillis(80))
                .cancelRunningFuture(true)
                .build());

        try (Resilience4jJobBuilder<ResilienceContext> builder = new Resilience4jJobBuilder<>()) {
            Resilience4jCommand<ResilienceContext, String> unstable = new Resilience4jCommand<ResilienceContext, String>(
                    ctx -> {
                        try {
                            Thread.sleep(200);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                        return "ok";
                    })
                    .withCircuitBreaker(cb)
                    .withRetry(retry)
                    .withTimeLimiter(tl, timeLimiterExecutor);

            // TimeLimiter throws TimeoutException; retry exhausts; no fallback defined -> ExecutionException
            try {
                var runner = builder
                        .addResilience4jNode("protected", unstable)
                        .run(new ResilienceContext());
                runner.getResult("protected");
                System.out.println("[Resilience4j] unexpected success");
            } catch (Exception e) {
                System.out.println("[Resilience4j] expected failure: " + (e.getCause() == null ? e.getClass().getSimpleName() : e.getCause().getClass().getSimpleName()));
            }
        }

        // Now add a fallback to demonstrate graceful degradation
        try (Resilience4jJobBuilder<ResilienceContext> builder = new Resilience4jJobBuilder<>()) {
            Resilience4jCommand<ResilienceContext, String> unstableWithFallback = new Resilience4jCommand<ResilienceContext, String>(
                    ctx -> {
                        throw new RuntimeException("boom");
                    })
                    .withCircuitBreaker(cb)
                    .withRetry(retry);

            // Note: Resilience4jCommand currently does not implement hasFallback; fallback is handled via decorator.
            // We show the direct decorator behavior by catching the exception.
            try {
                var runner = builder
                        .addResilience4jNode("withFallback", unstableWithFallback)
                        .run(new ResilienceContext());
                String r = runner.getResult("withFallback");
                System.out.println("[Resilience4j] result=" + r);
            } catch (Exception e) {
                System.out.println("[Resilience4j] fallback not triggered by DagFlow fallback path: " + (e.getCause() == null ? e.getClass().getSimpleName() : e.getCause().getClass().getSimpleName()));
            }
        }

        timeLimiterExecutor.shutdown();
    }

    private static void sentinelExample() throws Exception {
        FlowRule rule = new FlowRule();
        rule.setResource("blocked-demo");
        rule.setGrade(RuleConstant.FLOW_GRADE_QPS);
        rule.setCount(0);
        rule.setStrategy(RuleConstant.STRATEGY_DIRECT);
        rule.setControlBehavior(RuleConstant.CONTROL_BEHAVIOR_DEFAULT);
        FlowRuleManager.loadRules(List.of(rule));

        try (SentinelJobBuilder<ResilienceContext> builder = new SentinelJobBuilder<>()) {
            SentinelCommand<ResilienceContext, String> allowed = new SentinelCommand<>("allowed-demo", ctx -> "ok");
            SentinelCommand<ResilienceContext, String> blocked = new SentinelCommand<ResilienceContext, String>("blocked-demo", ctx -> "should-not-run")
                    .withFallback((ctx, cause) -> "sentinel-fallback");

            var runner = builder
                    .addSentinelNode("allowed", allowed)
                    .addSentinelNode("blocked", blocked)
                    .run(new ResilienceContext());

            System.out.println("[Sentinel] allowed=" + runner.getResult("allowed"));
            System.out.println("[Sentinel] blocked=" + runner.getResult("blocked"));
        }
    }

    private static void springCloudCbExample() throws Exception {
        try (SpringCloudCircuitBreakerJobBuilder<ResilienceContext> builder = new SpringCloudCircuitBreakerJobBuilder<>()) {
            SpringCloudCircuitBreakerCommand<ResilienceContext, String> cbCommand = new SpringCloudCircuitBreakerCommand<ResilienceContext, String>(
                    ctx -> {
                        throw new RuntimeException("service down");
                    })
                    .withCircuitBreaker(new SimpleCircuitBreaker("demo"))
                    .withFallback(t -> "cb-fallback");

            var runner = builder
                    .addCircuitBreakerNode("cb", cbCommand)
                    .run(new ResilienceContext());

            System.out.println("[SpringCloudCB] " + runner.getResult("cb"));
        }
    }
}
