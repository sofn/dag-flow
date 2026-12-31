package com.lesofn.dagflow.context;

import java.util.Objects;
import java.util.function.Function;

/**
 * Generic {@link ThreadLocal} propagator. By default propagates the reference stored
 * in the holder; supply a {@code copier} when the ThreadLocal holds mutable state that
 * must not be shared concurrently between nodes.
 */
public class ThreadLocalContextPropagator<T> implements ContextPropagator {

    private final ThreadLocal<T> holder;
    private final Function<? super T, ? extends T> copier;

    public ThreadLocalContextPropagator(ThreadLocal<T> holder) {
        this(holder, null);
    }

    public ThreadLocalContextPropagator(ThreadLocal<T> holder, Function<? super T, ? extends T> copier) {
        this.holder = Objects.requireNonNull(holder, "holder");
        this.copier = copier;
    }

    @Override
    public Object capture() {
        T current = holder.get();
        return copier != null && current != null ? copier.apply(current) : current;
    }

    @Override
    public Runnable wrap(Runnable task, Object capturedContext) {
        Objects.requireNonNull(task, "task");
        return () -> {
            T previous = holder.get();
            try {
                T captured = (T) capturedContext;
                install(copier != null && captured != null ? copier.apply(captured) : captured);
                task.run();
            } finally {
                install(previous);
            }
        };
    }

    private void install(T value) {
        if (value == null) {
            holder.remove();
        } else {
            holder.set(value);
        }
    }
}
