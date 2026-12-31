package com.lesofn.dagflow.spring.boot;

import com.lesofn.dagflow.JobBuilder;
import com.lesofn.dagflow.api.context.DagFlowContext;
import com.lesofn.dagflow.context.ContextPropagator;
import com.lesofn.dagflow.executor.DagFlowExecutor;
import com.lesofn.dagflow.listener.DagFlowListener;
import com.lesofn.dagflow.replay.DagFlowReplaySink;
import java.util.List;

/** Creates builders sharing the Spring-managed executor, listeners and optional replay persistence. */
public final class DagFlowJobBuilderFactory {
    private final DagFlowExecutor executor;
    private final List<DagFlowListener> listeners;
    private final ContextPropagator propagator;
    private final DagFlowReplaySink sink;
    private final boolean replayEnabled;

    public DagFlowJobBuilderFactory(DagFlowExecutor executor, List<DagFlowListener> listeners,
                                   ContextPropagator propagator, DagFlowReplaySink sink, boolean replayEnabled) {
        this.executor = executor;
        this.listeners = List.copyOf(listeners);
        this.propagator = propagator;
        this.sink = sink;
        this.replayEnabled = replayEnabled;
    }

    public <C extends DagFlowContext> JobBuilder<C> newBuilder() {
        JobBuilder<C> builder = new JobBuilder<C>().executor(executor).listeners(listeners);
        if (propagator != null) builder.contextPropagator(propagator);
        if (replayEnabled) builder.enableReplay();
        if (sink != null) builder.replaySink(sink);
        return builder;
    }
}
