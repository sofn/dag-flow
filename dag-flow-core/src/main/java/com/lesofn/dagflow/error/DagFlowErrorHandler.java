package com.lesofn.dagflow.error;

import com.lesofn.dagflow.api.context.DagFlowContext;

/**
 * Callback that decides how to handle a DAG-level execution failure.
 *
 * @param <C> the context type
 */
@FunctionalInterface
public interface DagFlowErrorHandler<C extends DagFlowContext> {

    /**
     * Called when the DAG execution fails (e.g., a node throws or the DAG times out).
     *
     * @param context the execution context
     * @param error   the root cause of the failure
     * @return the decision: {@link ErrorDecision#RETHROW} to propagate the exception,
     * or {@link ErrorDecision#IGNORE} to return the runner with partial results
     */
    ErrorDecision handle(C context, Throwable error);
}
