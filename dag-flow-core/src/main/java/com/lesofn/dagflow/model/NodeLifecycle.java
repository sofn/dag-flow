package com.lesofn.dagflow.model;

import java.util.concurrent.atomic.AtomicReference;

/** One immutable, atomically published state for the lifecycle and outcome of a node. */
final class NodeLifecycle {
    private enum Phase {
        WAITING, RUNNING, COMPLETING, FALLBACK, REJECTION_FALLBACK, TIMEOUT_FALLBACK,
        STOPPED, SKIPPED, RECORDED
    }

    private record Outcome(Phase phase, NodeState state, boolean degraded,
                           Throwable timeoutFailure, Throwable fallbackCause) {
        Outcome phase(Phase next) { return new Outcome(next, state, degraded, timeoutFailure, fallbackCause); }
        boolean fallback() {
            return phase == Phase.FALLBACK || phase == Phase.REJECTION_FALLBACK || phase == Phase.TIMEOUT_FALLBACK;
        }
        boolean stopping() {
            return phase == Phase.STOPPED || phase == Phase.COMPLETING || phase == Phase.SKIPPED || phase == Phase.REJECTION_FALLBACK
                    || phase == Phase.TIMEOUT_FALLBACK || phase == Phase.RECORDED;
        }
    }

    private final AtomicReference<Outcome> outcome = new AtomicReference<>(
            new Outcome(Phase.WAITING, NodeState.WAITING, false, null, null));

    boolean isRecorded() { return outcome.get().phase() == Phase.RECORDED; }

    NodeState state() { return outcome.get().state(); }
    boolean isStopping() { return outcome.get().stopping(); }
    Throwable timeoutFailure() { return outcome.get().timeoutFailure(); }
    Throwable fallbackCause() { return outcome.get().fallbackCause(); }
    boolean isFallbackCompleted() { return outcome.get().degraded(); }

    /** Completion has been claimed and its future is about to be published. */
    boolean isSettling() {
        Phase phase = outcome.get().phase();
        return phase == Phase.COMPLETING || phase == Phase.SKIPPED;
    }

    boolean begin() {
        Outcome current = outcome.get();
        return current.phase() == Phase.WAITING && outcome.compareAndSet(current,
                new Outcome(Phase.RUNNING, NodeState.RUNNING, false, null, null));
    }

    void markSkipped() {
        while (true) {
            Outcome current = outcome.get();
            if (current.phase() != Phase.RUNNING) return;
            if (outcome.compareAndSet(current, new Outcome(Phase.SKIPPED, NodeState.SKIPPED, false, null, null))) return;
        }
    }

    boolean claimCompletion() {
        while (true) {
            Outcome current = outcome.get();
            if (current.phase() != Phase.RUNNING && current.phase() != Phase.WAITING) return false;
            if (outcome.compareAndSet(current, current.phase(Phase.COMPLETING))) return true;
        }
    }

    boolean claimTimeout(boolean hasFallback, Throwable failure) {
        while (true) {
            Outcome current = outcome.get();
            if (current.phase() != Phase.RUNNING) return false;
            Outcome next = new Outcome(hasFallback ? Phase.TIMEOUT_FALLBACK : Phase.STOPPED,
                    NodeState.TIMEOUT, false, failure, hasFallback ? failure : null);
            if (outcome.compareAndSet(current, next)) return true;
        }
    }

    boolean claimFailureFallback(boolean markStopping, Throwable cause) {
        while (true) {
            Outcome current = outcome.get();
            if (current.phase() != Phase.RUNNING) return false;
            Outcome next = new Outcome(markStopping ? Phase.REJECTION_FALLBACK : Phase.FALLBACK,
                    current.state(), false, null, cause);
            if (outcome.compareAndSet(current, next)) return true;
        }
    }

    /** A fallback can publish only if cancellation has not taken ownership of its result. */
    boolean claimFallbackCompletion(boolean success) {
        while (true) {
            Outcome current = outcome.get();
            if (!current.fallback()) return false;
            Outcome next = new Outcome(Phase.COMPLETING, current.state(), success,
                    current.timeoutFailure(), current.fallbackCause());
            if (outcome.compareAndSet(current, next)) return true;
        }
    }

    /** Stop work while retaining an authorized timeout/rejection fallback. */
    void stopWork() {
        while (true) {
            Outcome current = outcome.get();
            if (current.stopping() || current.phase() == Phase.COMPLETING || current.phase() == Phase.SKIPPED) return;
            if (outcome.compareAndSet(current, current.phase(Phase.STOPPED))) return;
        }
    }

    /** Explicit DAG cancellation also stops an already-running fallback. */
    boolean requestCancel() {
        while (true) {
            Outcome current = outcome.get();
            if (current.phase() == Phase.RECORDED || current.phase() == Phase.COMPLETING || current.phase() == Phase.SKIPPED) return false;
            if (outcome.compareAndSet(current, current.phase(Phase.STOPPED))) return true;
        }
    }

    NodeState markRecorded(Throwable error, boolean futureCancelled) {
        while (true) {
            Outcome current = outcome.get();
            if (current.phase() == Phase.RECORDED) return null;
            NodeState state = current.state();
            if (state != NodeState.TIMEOUT && state != NodeState.SKIPPED) {
                state = futureCancelled || isCancellation(error) ? NodeState.CANCELLED
                        : error == null ? NodeState.SUCCESS : NodeState.FAILED;
            }
            Outcome next = new Outcome(Phase.RECORDED, state, current.degraded(),
                    current.timeoutFailure(), current.fallbackCause());
            if (outcome.compareAndSet(current, next)) return state;
        }
    }

    private static boolean isCancellation(Throwable error) {
        Throwable cause = error;
        while (cause instanceof java.util.concurrent.CompletionException && cause.getCause() != null) cause = cause.getCause();
        return cause instanceof java.util.concurrent.CancellationException;
    }
}
