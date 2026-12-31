package com.lesofn.dagflow.context;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Propagates thread-bound context (such as logging MDC or business ThreadLocals)
 * from the caller thread that runs a DAG to every node execution thread, including
 * retries, batch items and fallbacks.
 * <p>
 * The framework captures a snapshot once on the caller thread and wraps every unit
 * of user code (condition, attempt, batch item, fallback and timeout callback) so it
 * runs with the snapshot installed and restores the executing thread's previous
 * context afterwards.
 */
public interface ContextPropagator {

    /**
     * Capture the current thread's context state. Called once per DAG run on the thread calling {@code run}.
     *
     * @return an opaque snapshot (may be null)
     */
    Object capture();

    /**
     * Decorate {@code task} so that running it installs {@code capturedContext} and
     * restores whatever context was present on the executing thread beforehand.
     *
     * @param task            unit of work
     * @param capturedContext snapshot previously returned by {@link #capture()}
     * @return wrapped unit of work
     */
    Runnable wrap(Runnable task, Object capturedContext);

    /**
     * Built-in SLF4J MDC propagator.
     */
    static ContextPropagator mdc() {
        return MdcContextPropagator.getInstance();
    }

    /**
     * Propagate a single {@link ThreadLocal} value (reference copy).
     */
    static <T> ContextPropagator of(ThreadLocal<T> holder) {
        return new ThreadLocalContextPropagator<>(holder);
    }

    /**
     * Combine multiple propagators (e.g. MDC + a tenant ThreadLocal) into one.
     */
    static ContextPropagator combine(ContextPropagator... propagators) {
        return combine(Arrays.asList(propagators));
    }

    /**
     * Combine multiple propagators into one. The first propagator wraps outermost.
     */
    static ContextPropagator combine(List<? extends ContextPropagator> propagators) {
        Objects.requireNonNull(propagators, "propagators");
        if (propagators.isEmpty()) {
            throw new IllegalArgumentException("At least one ContextPropagator is required");
        }
        List<ContextPropagator> copy = new ArrayList<>(propagators.size());
        for (ContextPropagator p : propagators) {
            copy.add(Objects.requireNonNull(p, "propagator"));
        }
        List<ContextPropagator> immutable = Collections.unmodifiableList(copy);
        return new ContextPropagator() {
            @Override
            public Object capture() {
                List<Object> snapshots = new ArrayList<>(immutable.size());
                for (ContextPropagator p : immutable) {
                    snapshots.add(p.capture());
                }
                return snapshots;
            }

            @Override
            public Runnable wrap(Runnable task, Object capturedContext) {
                Objects.requireNonNull(task, "task");
                if (!(capturedContext instanceof List<?> snapshots) || snapshots.size() != immutable.size()) {
                    throw new IllegalArgumentException("Captured context does not belong to this composite propagator");
                }
                Runnable result = task;
                for (int i = immutable.size() - 1; i >= 0; i--) {
                    result = immutable.get(i).wrap(result, snapshots.get(i));
                }
                return result;
            }
        };
    }
}
