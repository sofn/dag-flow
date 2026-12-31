package com.lesofn.dagflow.listener;

import com.lesofn.dagflow.model.NodeState;

/**
 * Immutable lifecycle event emitted for a node.
 * <ul>
 *   <li>{@link Type#START} — node execution starts (once; skipped nodes only emit END)</li>
 *   <li>{@link Type#RETRY} — an attempt failed and another attempt is scheduled; {@code attempt}
 *       is the upcoming 1-based attempt number and {@code error} is the triggering failure</li>
 *   <li>{@link Type#FALLBACK} — the node's fallback has been claimed; {@code error} is the cause
 *       (original failure or TimeoutException) and {@code attempt} is attempts started so far</li>
 *   <li>{@link Type#END} — node reached its terminal outcome; {@code state}, {@code durationMs},
 *       {@code attempt} (total attempts started), {@code retryCount} and {@code degraded} are populated</li>
 * </ul>
 */
public final class DagFlowEvent {

    public enum Type {
        START, RETRY, FALLBACK, END
    }

    private final Type type;
    private final String nodeName;
    private final String nodeType;
    private final int attempt;
    private final int retryCount;
    private final int maxRetries;
    private final NodeState state;
    private final boolean degraded;
    private final Throwable error;
    private final long durationMs;
    private final long timestampMs;
    private final String threadName;

    public DagFlowEvent(Type type, String nodeName, String nodeType, int attempt, int retryCount, int maxRetries,
                        NodeState state, boolean degraded, Throwable error, long durationMs) {
        this.type = type;
        this.nodeName = nodeName;
        this.nodeType = nodeType;
        this.attempt = attempt;
        this.retryCount = retryCount;
        this.maxRetries = maxRetries;
        this.state = state;
        this.degraded = degraded;
        this.error = error;
        this.durationMs = durationMs;
        this.timestampMs = System.currentTimeMillis();
        this.threadName = Thread.currentThread().getName();
    }

    public Type getType() {
        return type;
    }

    public String getNodeName() {
        return nodeName;
    }

    public String getNodeType() {
        return nodeType;
    }

    public int getAttempt() {
        return attempt;
    }

    public int getRetryCount() {
        return retryCount;
    }

    public int getMaxRetries() {
        return maxRetries;
    }

    public NodeState getState() {
        return state;
    }

    public boolean isDegraded() {
        return degraded;
    }

    public Throwable getError() {
        return error;
    }

    public long getDurationMs() {
        return durationMs;
    }

    public long getTimestampMs() {
        return timestampMs;
    }

    public String getThreadName() {
        return threadName;
    }
}
