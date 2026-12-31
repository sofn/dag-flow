package com.lesofn.dagflow.replay;

/** Persists a completed replay. Called once before run returns or throws, after all node records. */
@FunctionalInterface
public interface DagFlowReplaySink {
    void save(DagFlowReplay replay);
}
