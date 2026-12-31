package com.lesofn.dagflow.api;

import com.lesofn.dagflow.api.context.DagFlowContext;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;

/** Nonblocking client operation whose stage is flattened before downstream nodes start. */
public interface CompletionStageCommand<C extends DagFlowContext, R> extends DagFlowCommand<C, R> {
    CompletionStage<R> runAsync(C context) throws Exception;

    /** Executor for invoking the client; completion does not hold this executor's worker. */
    default Executor executor() { return null; }

    @Override
    default R run(C context) {
        throw new UnsupportedOperationException("Use runAsync for a CompletionStageCommand");
    }
}
