package com.lesofn.dagflow.listener;

/**
 * Observes node lifecycle events of a DAG execution (start, retry, fallback, end).
 * <p>
 * Implement this single interface to build metrics, structured logging, alerting
 * or custom persistence. Listeners are invoked on node execution/scheduler threads;
 * they should be fast and non-blocking. Exceptions thrown by a listener are caught
 * and logged so they never affect DAG execution.
 */
@FunctionalInterface
public interface DagFlowListener {

    void onEvent(DagFlowEvent event);
}
