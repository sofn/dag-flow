package com.lesofn.dagflow.model;

/**
 * Single atomic lifecycle state machine for one node execution.
 * <p>
 * Replaces the scattered flags (started, stopping, completing, fallbackStarted,
 * skipped, recorded, timeoutFailure) that previously decided a node's terminal
 * state. Every transition is an atomic check-and-update under this monitor.
 */
final class NodeLifecycle {

    enum Phase {
        INIT, RUNNING, FALLBACK, TERMINAL
    }

    private Phase phase = Phase.INIT;
    private volatile NodeState state = NodeState.WAITING;
    private volatile boolean stopping;
    private boolean completionClaimed;
    private boolean fallbackClaimed;
    private boolean fallbackCompleted;
    private boolean recorded;
    private Throwable timeoutFailure;
    private Throwable fallbackCause;

    NodeState state() {
        return state;
    }

    boolean isStopping() {
        return stopping;
    }

    synchronized Throwable timeoutFailure() {
        return timeoutFailure;
    }

    synchronized Throwable fallbackCause() {
        return fallbackCause;
    }

    /** Claim the INIT -> RUNNING transition. Only one starter wins. */
    synchronized boolean begin() {
        if (phase != Phase.INIT || stopping) {
            return false;
        }
        phase = Phase.RUNNING;
        state = NodeState.RUNNING;
        return true;
    }

    /** Mark the node skipped by its execution condition. */
    synchronized void markSkipped() {
        if (phase == Phase.TERMINAL || stopping) {
            return;
        }
        phase = Phase.TERMINAL;
        state = NodeState.SKIPPED;
    }

    /** Claim normal completion so a concurrent timeout cannot start a fallback. */
    synchronized boolean claimCompletion() {
        if (stopping || completionClaimed || fallbackClaimed || phase == Phase.TERMINAL) {
            return false;
        }
        completionClaimed = true;
        return true;
    }

    /**
     * Claim a node-level timeout. If {@code hasFallback} is true, the caller must
     * run the fallback next; otherwise the caller completes the future exceptionally.
     */
    synchronized boolean claimTimeout(boolean hasFallback, Throwable failure) {
        if (stopping || completionClaimed || fallbackClaimed || phase == Phase.TERMINAL || recorded) {
            return false;
        }
        stopping = true;
        timeoutFailure = failure;
        state = NodeState.TIMEOUT;
        phase = hasFallback ? Phase.FALLBACK : Phase.TERMINAL;
        if (hasFallback) {
            fallbackClaimed = true;
            fallbackCause = failure;
        }
        return true;
    }

    /** Claim the single fallback for a business failure, batch failure or executor rejection. */
    synchronized boolean claimFailureFallback(boolean markStopping, Throwable cause) {
        if (stopping || fallbackClaimed || completionClaimed || phase == Phase.TERMINAL) {
            return false;
        }
        fallbackClaimed = true;
        fallbackCause = cause;
        phase = Phase.FALLBACK;
        if (markStopping) {
            stopping = true;
        }
        return true;
    }

    synchronized void markFallbackCompleted() {
        fallbackCompleted = true;
    }

    synchronized boolean isFallbackCompleted() {
        return fallbackCompleted;
    }

    synchronized void requestStop() {
        stopping = true;
    }

    /**
     * Record the terminal outcome once. Returns the published state, or null when
     * terminal recording already ran.
     */
    synchronized NodeState markRecorded(Throwable error, boolean futureCancelled) {
        if (recorded) {
            return null;
        }
        recorded = true;
        phase = Phase.TERMINAL;
        if (state != NodeState.SKIPPED && state != NodeState.TIMEOUT) {
            boolean cancelled = futureCancelled || isCancellation(error);
            state = cancelled ? NodeState.CANCELLED : error == null ? NodeState.SUCCESS : NodeState.FAILED;
        }
        return state;
    }

    private static boolean isCancellation(Throwable error) {
        Throwable cause = error;
        while (cause != null) {
            if (cause instanceof java.util.concurrent.CancellationException) {
                return true;
            }
            Throwable next = cause.getCause();
            if (next == cause || !(cause instanceof java.util.concurrent.CompletionException)) {
                return false;
            }
            cause = next;
        }
        return false;
    }
}
