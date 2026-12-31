package com.lesofn.dagflow.api;

import java.io.Serializable;
import java.util.Objects;

/** Typed reference used consistently for node registration, dependencies and result lookup. */
public record NodeRef<R>(String name, Class<R> type) implements Serializable {
    public NodeRef {
        if (name == null || name.isBlank()) throw new IllegalArgumentException("Node name must not be blank");
        Objects.requireNonNull(type, "type");
        if (type.isPrimitive()) throw new IllegalArgumentException("Use a boxed result type");
    }

    public static <R> NodeRef<R> of(String name, Class<R> type) { return new NodeRef<>(name, type); }
}
