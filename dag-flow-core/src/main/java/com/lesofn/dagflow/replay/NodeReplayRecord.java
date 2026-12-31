package com.lesofn.dagflow.replay;

import java.io.Serializable;
import java.util.List;

/**
 * Immutable record of a single node execution.
 *
 * @author sofn
 */
public class NodeReplayRecord implements Serializable {

    private static final long serialVersionUID = 1L;

    private final String nodeName;
    private final String nodeType;
    private final String threadName;
    private final List<String> dependencies;
    private final long startTimeMs;
    private final long endTimeMs;
    private final long startOffsetMs;
    private final long endOffsetMs;
    private final boolean success;
    private final String errorMessage;
    private final com.lesofn.dagflow.model.NodeState state;
    private final int attemptCount;
    private final int retryCount;
    private final boolean degraded;

    public com.lesofn.dagflow.model.NodeState getState() {
        return state != null ? state : success ? com.lesofn.dagflow.model.NodeState.SUCCESS : com.lesofn.dagflow.model.NodeState.FAILED;
    }

    public NodeReplayRecord(String nodeName, String nodeType, String threadName,
                            List<String> dependencies,
                            long startTimeMs, long endTimeMs,
                            long startOffsetMs, long endOffsetMs,
                            boolean success, String errorMessage) {
        this(nodeName, nodeType, threadName, dependencies, startTimeMs, endTimeMs, startOffsetMs, endOffsetMs,
                success, errorMessage, success ? com.lesofn.dagflow.model.NodeState.SUCCESS : com.lesofn.dagflow.model.NodeState.FAILED);
    }

    public NodeReplayRecord(String nodeName, String nodeType, String threadName, List<String> dependencies,
                            long startTimeMs, long endTimeMs, long startOffsetMs, long endOffsetMs,
                            boolean success, String errorMessage, com.lesofn.dagflow.model.NodeState state) {
        this(nodeName, nodeType, threadName, dependencies, startTimeMs, endTimeMs, startOffsetMs, endOffsetMs,
                success, errorMessage, state, 0, 0, false);
    }

    public NodeReplayRecord(String nodeName, String nodeType, String threadName, List<String> dependencies,
                            long startTimeMs, long endTimeMs, long startOffsetMs, long endOffsetMs,
                            boolean success, String errorMessage, com.lesofn.dagflow.model.NodeState state,
                            int attemptCount, int retryCount, boolean degraded) {
        this.state = state;
        this.nodeName = nodeName;
        this.nodeType = nodeType;
        this.threadName = threadName;
        this.dependencies = dependencies;
        this.startTimeMs = startTimeMs;
        this.endTimeMs = endTimeMs;
        this.startOffsetMs = startOffsetMs;
        this.endOffsetMs = endOffsetMs;
        this.success = success;
        this.errorMessage = errorMessage;
        this.attemptCount = attemptCount;
        this.retryCount = retryCount;
        this.degraded = degraded;
    }

    /** Total attempts started (0 for skipped nodes; sum over items for batch nodes). */
    public int getAttemptCount() {
        return attemptCount;
    }

    /** Number of retry attempts triggered. */
    public int getRetryCount() {
        return retryCount;
    }

    /** True when the node result was produced by its fallback. */
    public boolean isDegraded() {
        return degraded;
    }

    public String getNodeName() {
        return nodeName;
    }

    public String getNodeType() {
        return nodeType;
    }

    public String getThreadName() {
        return threadName;
    }

    public List<String> getDependencies() {
        return dependencies;
    }

    public long getStartTimeMs() {
        return startTimeMs;
    }

    public long getEndTimeMs() {
        return endTimeMs;
    }

    /**
     * Start time offset from DAG start (milliseconds)
     */
    public long getStartOffsetMs() {
        return startOffsetMs;
    }

    /**
     * End time offset from DAG start (milliseconds)
     */
    public long getEndOffsetMs() {
        return endOffsetMs;
    }

    /**
     * Duration in milliseconds
     */
    public long getDurationMs() {
        return endOffsetMs - startOffsetMs;
    }

    public boolean isSuccess() {
        return success;
    }

    public String getErrorMessage() {
        return errorMessage;
    }
}
