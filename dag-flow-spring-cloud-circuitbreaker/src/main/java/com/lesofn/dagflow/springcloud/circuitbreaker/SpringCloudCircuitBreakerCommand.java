package com.lesofn.dagflow.springcloud.circuitbreaker;

import com.lesofn.dagflow.api.AsyncCommand;
import com.lesofn.dagflow.api.context.DagFlowContext;
import org.springframework.cloud.client.circuitbreaker.CircuitBreaker;

import java.util.function.Function;

/**
 * Spring Cloud Circuit Breaker wrapper for dag-flow nodes.
 * <p>
 * Wraps a business function with a Spring Cloud {@link CircuitBreaker}. When the circuit is
 * open or the call fails, the configured fallback is invoked (if present).
 *
 * @author sofn
 */
public class SpringCloudCircuitBreakerCommand<C extends DagFlowContext, R> implements AsyncCommand<C, R> {

    private final Function<C, R> function;
    private CircuitBreaker circuitBreaker;
    private Function<Throwable, R> fallback;

    public SpringCloudCircuitBreakerCommand(Function<C, R> function) {
        this.function = function;
    }

    /**
     * Set the Spring Cloud Circuit Breaker instance.
     */
    public SpringCloudCircuitBreakerCommand<C, R> withCircuitBreaker(CircuitBreaker circuitBreaker) {
        this.circuitBreaker = circuitBreaker;
        return this;
    }

    /**
     * Set a fallback that is invoked when the circuit is open or the call fails.
     */
    public SpringCloudCircuitBreakerCommand<C, R> withFallback(Function<Throwable, R> fallback) {
        this.fallback = fallback;
        return this;
    }

    @Override
    public R run(C context) throws Exception {
        if (circuitBreaker == null) {
            return function.apply(context);
        }
        if (fallback != null) {
            return circuitBreaker.run(() -> function.apply(context), fallback);
        }
        return circuitBreaker.run(() -> function.apply(context));
    }
}
