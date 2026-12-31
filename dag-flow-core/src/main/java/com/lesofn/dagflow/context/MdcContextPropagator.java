package com.lesofn.dagflow.context;

import org.slf4j.MDC;

import java.util.Map;
import java.util.Objects;

/**
 * Propagates SLF4J {@link MDC} entries (traceId, requestId, etc.) to node, retry,
 * batch item and fallback threads, restoring each worker thread's previous MDC map
 * when the wrapped unit of work finishes.
 */
public final class MdcContextPropagator implements ContextPropagator {

    private static final MdcContextPropagator INSTANCE = new MdcContextPropagator();

    public static MdcContextPropagator getInstance() {
        return INSTANCE;
    }

    public MdcContextPropagator() {
    }

    @Override
    public Object capture() {
        return MDC.getCopyOfContextMap();
    }

    @Override
    public Runnable wrap(Runnable task, Object capturedContext) {
        Objects.requireNonNull(task, "task");
        @SuppressWarnings("unchecked")
        Map<String, String> capturedMap = (Map<String, String>) capturedContext;
        return () -> {
            Map<String, String> previous = MDC.getCopyOfContextMap();
            try {
                install(capturedMap);
                task.run();
            } finally {
                install(previous);
            }
        };
    }

    private static void install(Map<String, String> contextMap) {
        if (contextMap == null || contextMap.isEmpty()) {
            MDC.clear();
        } else {
            MDC.setContextMap(contextMap);
        }
    }
}
