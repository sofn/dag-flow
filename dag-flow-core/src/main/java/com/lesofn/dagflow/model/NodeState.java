package com.lesofn.dagflow.model;

/** Lifecycle of one node in one DAG execution. */
public enum NodeState {
    WAITING, RUNNING, SUCCESS, FAILED, TIMEOUT, CANCELLED, SKIPPED
}
