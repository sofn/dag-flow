package com.lesofn.dagflow.sentinel;

import com.alibaba.csp.sentinel.Entry;
import com.alibaba.csp.sentinel.SphU;
import com.alibaba.csp.sentinel.slots.block.BlockException;
import com.lesofn.dagflow.api.AsyncCommand;
import com.lesofn.dagflow.api.context.DagFlowContext;

import java.util.function.BiFunction;

/**
 * Sentinel-protected DAG node command.
 * <p>
 * Wraps a business function with a Sentinel resource. When Sentinel rules (flow control,
 * degrade, hot-param, etc.) block the call, a {@link BlockException} is thrown and may be
 * handled by the configured fallback.
 *
 * @author sofn
 */
public class SentinelCommand<C extends DagFlowContext, R> implements AsyncCommand<C, R> {

    private final String resourceName;
    private final java.util.function.Function<C, R> function;
    private BiFunction<C, Throwable, R> fallback;

    public SentinelCommand(String resourceName, java.util.function.Function<C, R> function) {
        this.resourceName = resourceName;
        this.function = function;
    }

    /**
     * Configure a fallback that is invoked when Sentinel blocks the call or the business function fails.
     */
    public SentinelCommand<C, R> withFallback(BiFunction<C, Throwable, R> fallback) {
        this.fallback = fallback;
        return this;
    }

    @Override
    public R run(C context) throws Exception {
        Entry entry = null;
        try {
            entry = SphU.entry(resourceName);
            return function.apply(context);
        } catch (RuntimeException | Error failure) {
            com.alibaba.csp.sentinel.Tracer.traceEntry(failure, entry);
            throw failure;
        } finally {
            if (entry != null) {
                entry.exit();
            }
        }
    }

    @Override
    public boolean hasFallback() {
        return fallback != null;
    }

    @Override
    public R fallback(C context, Throwable cause) {
        if (fallback != null) {
            return fallback.apply(context, cause);
        }
        return null;
    }
}
