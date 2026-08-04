package com.lesofn.dagflow.error;

/**
 * Decision returned by a {@link DagFlowErrorHandler} after a DAG-level failure.
 */
public enum ErrorDecision {
    /**
     * Propagate the error to the caller (default behavior).
     */
    RETHROW,

    /**
     * Suppress the error and return the {@link com.lesofn.dagflow.JobRunner}
     * so the caller can inspect partial results.
     */
    IGNORE
}
