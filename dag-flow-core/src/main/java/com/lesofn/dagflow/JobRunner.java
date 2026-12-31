package com.lesofn.dagflow;

import com.lesofn.dagflow.api.DagFlowCommand;
import com.lesofn.dagflow.api.NodeRef;
import com.lesofn.dagflow.replay.DagFlowReplaySink;
import com.lesofn.dagflow.api.context.DagFlowContext;
import com.lesofn.dagflow.context.ContextPropagator;
import com.lesofn.dagflow.error.DagFlowErrorHandler;
import com.lesofn.dagflow.error.ErrorDecision;
import com.lesofn.dagflow.executor.DagFlowExecutor;
import com.lesofn.dagflow.exception.DagFlowCycleException;
import com.lesofn.dagflow.exception.DagFlowRunException;
import com.lesofn.dagflow.listener.DagFlowListener;
import com.lesofn.dagflow.model.DagNode;
import com.lesofn.dagflow.model.DagNodeCheck;
import com.lesofn.dagflow.model.DagNodeFactory;
import com.lesofn.dagflow.replay.DagFlowReplay;
import com.lesofn.dagflow.replay.DagFlowReplayCollector;
import com.lesofn.dagflow.tracing.DagFlowTracing;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import lombok.extern.slf4j.Slf4j;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * @author sofn
 * @version 1.0 Created at: 2020-10-29 16:17
 */
@Slf4j
public class JobRunner<C extends DagFlowContext> {

    private final Map<String, CompletableFuture<?>> futureMap = new HashMap<>();
    private final Map<Class<?>, String> classNodeNameMap = new HashMap<>();
    private DagFlowReplay replayRecord;
    private DagFlowReplaySink replaySink;
    private DagFlowErrorHandler<C> errorHandler;
    private boolean failFast;
    private ContextPropagator contextPropagator;
    private List<DagFlowListener> listeners = List.of();
    private java.util.Set<String> optionalDepNames = java.util.Set.of();
    private volatile Collection<DagNode<C, ?>> runningNodes = java.util.List.of();
    private volatile boolean cancelled;

    /** Interrupt submitted work and prevent waiting nodes from starting. */
    public void cancel() {
        cancelled = true;
        runningNodes.forEach(DagNode::cancel);
    }

    void setReplaySink(DagFlowReplaySink sink) { this.replaySink = sink; }

    void setFailFast(boolean enabled) { failFast = enabled; }

    void setContextPropagator(ContextPropagator propagator) { this.contextPropagator = propagator; }

    void setListeners(List<DagFlowListener> listeners) {
        this.listeners = listeners == null ? List.of() : new ArrayList<>(listeners);
    }

    /**
     * Get the replay record after execution (null if replay was not enabled).
     */
    public DagFlowReplay getReplayRecord() {
        return replayRecord;
    }

    void setErrorHandler(DagFlowErrorHandler<C> errorHandler) {
        this.errorHandler = errorHandler;
    }

    JobRunner<C> run(C context, DagNodeFactory<C> nodeFactory) throws ExecutionException, InterruptedException {
        return run(context, nodeFactory.getNodes(), false, null);
    }

    JobRunner<C> run(C context, DagNodeFactory<C> nodeFactory, boolean replayEnabled) throws ExecutionException, InterruptedException {
        return run(context, nodeFactory.getNodes(), replayEnabled, null);
    }

    JobRunner<C> run(C context, Collection<DagNode<C, ?>> nodes, boolean replayEnabled, Duration dagTimeout) throws ExecutionException, InterruptedException {
        boolean hasCycle = DagNodeCheck.hasCycle(nodes);
        if (hasCycle) {
            throw new DagFlowCycleException("Cycle detected in DAG nodes");
        }

        // Capture thread-bound context once on the caller thread before any node starts.
        Object contextSnapshot = contextPropagator != null ? contextPropagator.capture() : null;

        // Replay collector (null when disabled — zero overhead)
        DagFlowReplayCollector collector = replayEnabled ? new DagFlowReplayCollector() : null;
        List<DagFlowListener> runListeners;
        if (collector != null) {
            List<DagFlowListener> combined = new ArrayList<>(listeners);
            combined.add(collector);
            runListeners = List.copyOf(combined);
        } else {
            runListeners = List.copyOf(listeners);
        }

        Span dagSpan = DagFlowTracing.startDagSpan(nodes.size());
        Context dagContext = Context.current().with(dagSpan);
        try (Scope ignored = dagSpan.makeCurrent()) {
            //设置 OTel 父上下文到每个节点
            for (DagNode<C, ?> node : nodes) {
                node.setParentTraceContext(dagContext);
                node.setListeners(runListeners);
                node.setContextPropagation(contextPropagator, contextSnapshot);
            }

            // Outputs are mandatory. Follow only required edges from each output; an optional
            // subtree (including its required ancestors) cannot fail the whole request.
            java.util.Set<DagNode<C, ?>> consumed = new java.util.HashSet<>();
            nodes.forEach(node -> consumed.addAll(node.getDepends()));
            java.util.Set<DagNode<C, ?>> mandatory = new java.util.HashSet<>();
            java.util.ArrayDeque<DagNode<C, ?>> pending = new java.util.ArrayDeque<>();
            nodes.stream().filter(node -> !consumed.contains(node)).forEach(pending::add);
            while (!pending.isEmpty()) {
                DagNode<C, ?> node = pending.removeFirst();
                if (mandatory.add(node)) node.getDepends().stream().filter(dep -> !node.isOptionalDepend(dep)).forEach(pending::add);
            }
            java.util.Set<String> optionalOnlyNames = nodes.stream().filter(node -> !mandatory.contains(node))
                    .map(DagNode::getName).collect(java.util.stream.Collectors.toSet());
            java.util.Set<String> optionalLookupNames = new java.util.HashSet<>(optionalOnlyNames);
            nodes.forEach(node -> optionalLookupNames.addAll(node.getOptionalDependNames()));
            this.optionalDepNames = java.util.Set.copyOf(optionalLookupNames);

            //Phase 1: 注册所有节点 future，并为有依赖的节点绑定触发链
            for (DagNode<C, ?> node : nodes) {
                futureMap.put(node.getName(), node.getFuture());
                if (node.getClazz() != null) {
                    classNodeNameMap.putIfAbsent(node.getClazz(), node.getName());
                }

                if (node.getInstance() != null) classNodeNameMap.putIfAbsent(node.getInstance().getClass(), node.getName());

                // Register node in replay collector
                if (collector != null) {
                    List<String> deps = node.getDepends().stream()
                            .map(DagNode::getName)
                            .collect(Collectors.toList());
                    collector.registerNode(node.getName(), node.getCommandType(), deps);
                }
                if (!node.getDepends().isEmpty()) {
                    List<DagNode<C, ?>> requiredDeps = node.getDepends().stream()
                            .filter(dep -> !node.isOptionalDepend(dep))
                            .collect(Collectors.toList());
                    // A required dependency failure propagates immediately (existing behavior).
                    for (DagNode<C, ?> requiredDep : requiredDeps) {
                        requiredDep.getFuture().whenComplete((value, failure) -> {
                            if (failure != null) node.getFuture().completeExceptionally(failure);
                        });
                    }
                    // Start only once ALL dependencies (required and optional) have terminated,
                    // so failed optional dependencies still preserve ordering.
                    CompletableFuture<?>[] settledDeps = node.getDepends().stream()
                            .map(dep -> dep.getFuture().handle((value, failure) -> Boolean.TRUE))
                            .toArray(CompletableFuture[]::new);
                    CompletableFuture.allOf(settledDeps).whenComplete((v, e) -> {
                        if (node.getFuture().isDone()) return;
                        for (DagNode<C, ?> requiredDep : requiredDeps) {
                            CompletableFuture<Object> depFuture = requiredDep.getFuture();
                            if (depFuture.isCompletedExceptionally() || depFuture.isCancelled()) {
                                Throwable cause = null;
                                try {
                                    depFuture.join();
                                } catch (Throwable failure) {
                                    cause = failure instanceof java.util.concurrent.CompletionException && failure.getCause() != null
                                            ? failure.getCause() : failure;
                                }
                                node.getFuture().completeExceptionally(cause != null ? cause
                                        : new IllegalStateException("Required dependency failed: " + requiredDep.getName()));
                                return;
                            }
                        }
                        node.startNode(context);
                    });
                }
            }

            // Publish only after every future exists; a cancel that arrived earlier is applied here.
            this.runningNodes = nodes;
            if (cancelled) cancel();
            context.setRunner(this);
            CompletableFuture<?>[] barrierFutures = nodes.stream()
                    .map(node -> optionalOnlyNames.contains(node.getName())
                            ? node.getFuture().handle((value, failure) -> (Object) null)
                            : (CompletableFuture<?>) node.getFuture())
                    .toArray(CompletableFuture[]::new);
            CompletableFuture<Void> allFuture = CompletableFuture.allOf(barrierFutures);
            if (failFast) {
                nodes.forEach(node -> node.getFuture().whenComplete((v, error) -> {
                    if (error != null && optionalOnlyNames.contains(node.getName())) return;
                    // Preserve get()'s ExecutionException contract for cancelled nodes as well.
                    Throwable failure = error instanceof java.util.concurrent.CancellationException
                            ? new java.util.concurrent.CompletionException(error) : error;
                    if (error != null && allFuture.completeExceptionally(failure)) nodes.forEach(DagNode::cancel);
                }));
            }
            if (dagTimeout != null) {
                allFuture.orTimeout(dagTimeout.toMillis(), TimeUnit.MILLISECONDS);
                // JVM-wide deadline threads must never run cancellation listeners.
                allFuture.whenCompleteAsync((v, e) -> {
                    if (e instanceof java.util.concurrent.TimeoutException) nodes.forEach(DagNode::cancel);
                }, DagFlowExecutor::runControl);
            }

            //Phase 2: 启动所有无依赖的根节点
            for (DagNode<C, ?> node : nodes) {
                if (node.getDepends().isEmpty()) {
                    log.debug("start node direct: {}", node.getName());
                    node.startNode(context);
                }
            }

            allFuture.get();
            nodes.forEach(DagNode::finishRecording);
            DagFlowTracing.endSpanOk(dagSpan);
            if (collector != null) {
                collector.onDagEnd(true);
                this.replayRecord = collector.build();
            }
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            if (cause instanceof java.util.concurrent.TimeoutException || failFast) nodes.forEach(DagNode::cancel);
            nodes.forEach(DagNode::finishRecording);
            if (errorHandler != null && errorHandler.handle(context, cause) == ErrorDecision.IGNORE) {
                DagFlowTracing.endSpanOk(dagSpan);
                if (collector != null) {
                    collector.onDagEnd(true);
                    this.replayRecord = collector.build();
                }
                log.warn("DagFlow execution error ignored by error handler: {}", cause.getMessage(), cause);
                return this;
            }
            DagFlowTracing.endSpanError(dagSpan, e);
            if (collector != null) {
                collector.onDagEnd(false);
                this.replayRecord = collector.build();
            }
            throw e;
        } catch (Exception e) {
            if (e instanceof InterruptedException) nodes.forEach(DagNode::cancel);
            nodes.forEach(DagNode::finishRecording);
            DagFlowTracing.endSpanError(dagSpan, e);
            if (collector != null) {
                collector.onDagEnd(false);
                this.replayRecord = collector.build();
            }
            throw e;
        } finally {
            if (replaySink != null && replayRecord != null) {
                try { replaySink.save(replayRecord); }
                catch (Throwable failure) { log.warn("DagFlow replay sink failed", failure); }
            }
        }
        return this;
    }

    public <R> R getResult(NodeRef<R> reference) { return reference.type().cast(getResult(reference.name())); }
    public <R> R getResultNow(NodeRef<R> reference) { return reference.type().cast(getResultNow(reference.name())); }
    public <R> Optional<R> tryGetResult(NodeRef<R> reference) {
        try { return Optional.ofNullable(getResult(reference)); }
        catch (RuntimeException failure) { return Optional.empty(); }
    }

    public <T> T getResult(String nodeName) {
        CompletableFuture<?> future = futureMap.get(nodeName);
        if (future == null) {
            throw new DagFlowRunException("Node not registered: " + nodeName);
        }
        return getFutureValue(nodeName, future);
    }

    public <T> T getResult(Class<? extends DagFlowCommand<?, T>> clazz) {
        String nodeName = classNodeNameMap.get(clazz);
        if (nodeName == null) {
            throw new DagFlowRunException("Node not registered: " + DagNodeFactory.getClassNodeName(clazz));
        }
        CompletableFuture<?> future = futureMap.get(nodeName);
        return getFutureValue(nodeName, future);
    }

    public Optional<Object> tryGetResult(String nodeName) {
        try {
            return Optional.ofNullable(getResult(nodeName));
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    public <T> Optional<T> tryGetResult(Class<? extends DagFlowCommand<?, T>> clazz) {
        try {
            return Optional.ofNullable(getResult(clazz));
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    @SuppressWarnings("unchecked")
    public <T> T getResultOrDefault(String nodeName, T defaultValue) {
        try {
            Object result = getResult(nodeName);
            return result != null ? (T) result : defaultValue;
        } catch (Exception e) {
            return defaultValue;
        }
    }

    public <T> T getResultOrDefault(Class<? extends DagFlowCommand<?, T>> clazz, T defaultValue) {
        return tryGetResult(clazz).orElse(defaultValue);
    }

    @SuppressWarnings("unchecked")
    private <T> T getFutureValue(String nodeName, CompletableFuture<?> future) {
        try {
            return (T) future.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DagFlowRunException("node interrupted: " + nodeName, e);
        } catch (ExecutionException e) {
            if (optionalDepNames.contains(nodeName)) {
                return null;
            }
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException) {
                throw (RuntimeException) cause;
            }
            throw new DagFlowRunException("node run error: " + nodeName, cause);
        } catch (java.util.concurrent.CancellationException e) {
            if (optionalDepNames.contains(nodeName)) {
                return null;
            }
            throw e;
        }
    }

    public <T> T getResultNow(String nodeName) {
        CompletableFuture<?> future = futureMap.get(nodeName);
        if (future == null) {
            throw new DagFlowRunException("Node not registered: " + nodeName);
        }
        if (!future.isDone()) {
            throw new DagFlowRunException("getResultNow error, please add depend: " + nodeName);
        }
        return getFutureValue(nodeName, future);
    }

    @SuppressWarnings("unchecked")
    public <T> T getResultNow(Class<? extends DagFlowCommand<?, T>> clazz) {
        String nodeName = classNodeNameMap.get(clazz);
        if (nodeName == null) {
            throw new DagFlowRunException("Node not registered: " + DagNodeFactory.getClassNodeName(clazz));
        }
        return getResultNow(nodeName);
    }
}
