package com.lesofn.dagflow.model;

import com.lesofn.dagflow.api.AsyncCommand;
import com.lesofn.dagflow.api.BatchCommand;
import com.lesofn.dagflow.api.BatchStrategy;
import com.lesofn.dagflow.api.CalcCommand;
import com.lesofn.dagflow.api.CompletionStageCommand;
import com.lesofn.dagflow.api.RetryBackoff;
import com.lesofn.dagflow.api.DagFlowCommand;
import com.lesofn.dagflow.api.SyncCommand;
import com.lesofn.dagflow.api.context.DagFlowContext;
import com.lesofn.dagflow.context.ContextPropagator;
import com.lesofn.dagflow.executor.DagFlowDefaultExecutor;
import com.lesofn.dagflow.executor.DagFlowExecutor;
import com.lesofn.dagflow.listener.DagFlowEvent;
import com.lesofn.dagflow.listener.DagFlowListener;
import com.lesofn.dagflow.tracing.DagFlowTracing;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import lombok.AccessLevel;
import lombok.Data;
import lombok.Getter;
import lombok.Setter;
import lombok.EqualsAndHashCode;
import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

/**
 * @author sofn
 * @version 1.0 Created at: 2021-11-02 15:47
 */
@Data
@Slf4j
@EqualsAndHashCode(of = {"name"})
public class DagNode<C extends DagFlowContext, T extends DagFlowCommand<C, ?>> {

    /**
     * 名称，一次job中唯一
     */
    private String name;

    @FunctionalInterface
    private interface Supplier<R> { R get() throws Throwable; }

    private record Pair<L, R>(L left, R right) {
        static <L, R> Pair<L, R> of(L left, R right) { return new Pair<>(left, right); }
        L getLeft() { return left; }
        R getRight() { return right; }
    }


    /**
     * 类
     */
    private Class<T> clazz;

    /**
     * 实例
     */
    private T instance;

    /**
     * 依赖，保存顺序
     */
    private Set<DagNode<C, ?>> depends = new LinkedHashSet<>();

    /**
     * Names of dependencies declared via dependOptional. Edges are also kept in {@link #depends}
     * so cycle detection and execution ordering treat them as graph dependencies.
     */
    private Set<String> optionalDependNames = new LinkedHashSet<>();

    /**
     * 异步结果
     */
    private volatile CompletableFuture<Object> future;

    /**
     * 执行器覆盖（如虚拟线程），优先级高于命令默认执行器
     */
    private Executor executorOverride;

    /**
     * 当前 DAG 的共享执行器；优先级低于 executorOverride，高于全局静态池
     */
    private DagFlowExecutor dagFlowExecutor;

    /** This run, or an enclosing run sharing the executor, has a DAG deadline. */
    private boolean dagTimeoutBounded;

    /**
     * 节点级超时（毫秒），0 表示不超时
     */
    private long timeoutMillis;

    /** Max concurrent batch items for a BatchCommand (0 = unlimited). */
    private int maxConcurrency;

    /**
     * OTel 父上下文，由 JobRunner 在 run 时设置
     */
    private Context parentTraceContext;

    /**
     * Listeners observing this node run (includes DagFlowReplayCollector when replay is enabled).
     */
    @lombok.ToString.Exclude
    private volatile List<DagFlowListener> listeners = List.of();
    private final AtomicInteger attemptCounter = new AtomicInteger();
    private final AtomicInteger retryCounter = new AtomicInteger();
    private volatile long nodeStartNanos;
    private final Queue<DagFlowEvent> events = new ArrayDeque<>();
    private volatile Thread notifyingThread;
    private final CompletableFuture<Void> terminalPublished = new CompletableFuture<>();

    /**
     * Node-level timeout, set by builder. Takes priority over command's timeout().
     */
    private Duration timeout;

    /**
     * Per-attempt timeout, set by builder or command attemptTimeout(). Independent of node timeout.
     */
    private Duration attemptTimeout;

    /**
     * Maximum number of retries (0 = no retry).
     */
    private int maxRetries;

    /**
     * Delay between retries.
     */
    private Duration retryDelay;
    private Predicate<Throwable> retryWhen = failure -> true;
    private boolean exponentialBackoff;
    private RetryBackoff retryBackoff;
    private Class<?> resultType;

    /**
     * Execution condition. If set and evaluates to false, node is skipped.
     */
    private Predicate<C> condition;

    @Getter(AccessLevel.NONE)
    @Setter(AccessLevel.NONE)
    private NodeLifecycle lifecycle = new NodeLifecycle();
    private volatile Span activeSpan;
    @Getter(AccessLevel.NONE)
    @Setter(AccessLevel.NONE)
    private ContextPropagator contextPropagator;
    @Getter(AccessLevel.NONE)
    @Setter(AccessLevel.NONE)
    @lombok.ToString.Exclude
    private Object contextSnapshot;
    private final Queue<NodeTask> tasks = new java.util.concurrent.ConcurrentLinkedQueue<>();
    private final Queue<java.util.concurrent.Future<?>> scheduledTasks = new java.util.concurrent.ConcurrentLinkedQueue<>();
    private final Queue<CompletableFuture<?>> children = new java.util.concurrent.ConcurrentLinkedQueue<>();
    private final Set<java.util.concurrent.Future<?>> clientStages = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final Set<CompletableFuture<?>> pendingAttempts = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private static final class NodeTask extends FutureTask<Void> {
        private volatile Thread runner;
        private volatile boolean interruptSent;

        NodeTask(Runnable work) { super(work, null); }

        @Override public void run() {
            boolean pending = !isDone();
            runner = Thread.currentThread();
            try { super.run(); }
            finally {
                runner = null;
                // The task may run on a caller-owned thread: do not leak our own interrupt into it.
                if (pending && interruptSent && isCancelled()) Thread.interrupted();
            }
        }

        void stop() {
            boolean interrupt = runner != Thread.currentThread();
            // The task may start between this check and cancel, so record the interrupt unconditionally.
            if (interrupt) interruptSent = true;
            cancel(interrupt);
        }
    }

    private void dispatch(Executor executor, Runnable runnable) {
        if (lifecycle.isStopping() || getFuture().isDone()) return;
        Runnable contextualWork = wrapContext(runnable);
        NodeTask task = new NodeTask(() -> {
            if (!lifecycle.isStopping() && !getFuture().isDone()) {
                try { contextualWork.run(); }
                catch (Throwable failure) { completeFailure(getFuture(), failure); }
            }
        });
        tasks.add(task);
        if (lifecycle.isStopping() || getFuture().isDone()) task.cancel(true);
        else if (executor == null) task.run();
        else executor.execute(task);
    }

    private void stopTasks() {
        lifecycle.stopWork();
        clientStages.forEach(stage -> stage.cancel(true));
        pendingAttempts.forEach(task -> task.cancel(true));
        scheduledTasks.forEach(task -> task.cancel(false));
        tasks.forEach(NodeTask::stop);
        children.forEach(child -> { if (!child.isDone()) child.cancel(true); });
    }


    public DagNode(String name) {
        this.name = name;
    }

    public DagNode(String name, Class<T> clazz) {
        this.name = name;
        this.clazz = clazz;
    }

    public DagNode(String name, T instance) {
        this.name = name;
        this.instance = instance;
    }

    public boolean addDepend(DagNode<C, ?> depend) {
        this.optionalDependNames.remove(depend.getName());
        return this.depends.add(depend);
    }

    public boolean addDepends(Collection<DagNode<C, ?>> depends) {
        boolean changed = false;
        for (DagNode<C, ?> depend : depends) changed |= addDepend(depend);
        return changed;
    }

    public boolean addDepends(DagNode<C, ?>[] depends) {
        return addDepends(Arrays.asList(depends));
    }

    public boolean addOptionalDepend(DagNode<C, ?> depend) {
        if (depend == null) throw new IllegalArgumentException("dependency");
        if (depends.contains(depend) && !optionalDependNames.contains(depend.getName())) return false;
        boolean added = this.depends.add(depend);
        this.optionalDependNames.add(depend.getName());
        return added;
    }

    public boolean isOptionalDepend(DagNode<C, ?> depend) {
        return depend != null && this.optionalDependNames.contains(depend.getName());
    }

    /**
     * 初始化，以便Builder可以复用
     */
    public void init() {
        this.lifecycle = new NodeLifecycle();
        this.future = null;
    }

    public NodeState getState() {
        return lifecycle.state();
    }

    /**
     * Configure propagation of caller thread context (MDC / ThreadLocal) into this node's execution.
     */
    public void setListeners(List<DagFlowListener> listeners) {
        this.listeners = listeners == null ? List.of() : List.copyOf(listeners);
    }

    private void emitEvent(DagFlowEvent.Type type, int attempt, int retryCount, NodeState state,
                           boolean degraded, Throwable error, long durationMs) {
        synchronized (lifecycle) {
            if (type != DagFlowEvent.Type.END && lifecycle.isRecorded()) return;
            events.add(new DagFlowEvent(type, name, getCommandType(), attempt, retryCount, maxRetries,
                    state, degraded, error, durationMs));
            if (notifyingThread != null) return;
            notifyingThread = Thread.currentThread();
        }
        while (true) {
            DagFlowEvent event;
            synchronized (lifecycle) {
                event = events.poll();
                if (event == null) { notifyingThread = null; return; }
            }
            for (DagFlowListener listener : listeners) {
                try {
                    Context eventContext = parentTraceContext != null ? parentTraceContext : Context.current();
                    if (activeSpan != null) eventContext = eventContext.with(activeSpan);
                    wrapContext(eventContext.wrap(() -> listener.onEvent(event))).run();
                }
                catch (Throwable failure) {
                    log.warn("DagFlow listener {} threw on {} event for node [{}]", listener.getClass().getName(), event.getType(), name, failure);
                }
            }
            if (event.getType() == DagFlowEvent.Type.END) terminalPublished.complete(null);
        }
    }

    public void setContextPropagation(ContextPropagator contextPropagator, Object contextSnapshot) {
        this.contextPropagator = contextPropagator;
        this.contextSnapshot = contextSnapshot;
    }

    private Runnable wrapContext(Runnable task) {
        Runnable scoped = dagFlowExecutor != null ? dagFlowExecutor.contextualize(task, dagTimeoutBounded) : task;
        return contextPropagator != null ? contextPropagator.wrap(scoped, contextSnapshot) : scoped;
    }

    private boolean runConditionWithContext(C context) {
        if (contextPropagator == null) return condition.test(context);
        boolean[] result = new boolean[1];
        contextPropagator.wrap(() -> result[0] = condition.test(context), contextSnapshot).run();
        return result[0];
    }

    /**
     * 获取getCompletableFuture 有可能没执行
     *
     * @return CompletableFuture
     */
    public synchronized CompletableFuture<Object> getFuture() {
        if (this.future == null) {
            this.future = new CompletableFuture<>();
            this.future.whenComplete((value, error) -> recordCompletion(error));
        }
        return this.future;
    }

    private void recordCompletion(Throwable error) {
        NodeState terminalState;
        synchronized (lifecycle) { terminalState = lifecycle.markRecorded(error, getFuture().isCancelled()); }
        if (terminalState == null) return;
        scheduledTasks.forEach(task -> task.cancel(false));
        Throwable cause = error;
        while (cause instanceof java.util.concurrent.CompletionException && cause.getCause() != null) cause = cause.getCause();
        Throwable timeoutCause = lifecycle.timeoutFailure();
        Throwable recordedError = timeoutCause != null ? timeoutCause : cause;
        boolean degraded = lifecycle.isFallbackCompleted();
        try {
            DagFlowTracing.markSummary(activeSpan, attemptCounter.get(), retryCounter.get(), degraded);
            if (recordedError == null) DagFlowTracing.endSpanOk(activeSpan);
            else DagFlowTracing.endSpanError(activeSpan, recordedError);
        } catch (Throwable failure) {
            // A tracing extension must not prevent the END notification awaited by finishRecording.
            log.warn("DagFlow tracing failed for node [{}]", name, failure);
        }
        long durationMs = nodeStartNanos > 0 ? Math.max(0, (System.nanoTime() - nodeStartNanos) / 1_000_000) : 0L;
        emitEvent(DagFlowEvent.Type.END, attemptCounter.get(), retryCounter.get(), terminalState, degraded, recordedError, durationMs);
        if (error != null) stopTasks();
    }

    /** Ensure terminal observability is published before the runner returns. */
    public void finishRecording() {
        if (!getFuture().isDone() && !lifecycle.isSettling()) return;
        Throwable error = null;
        try { getFuture().join(); }
        catch (java.util.concurrent.CompletionException failure) { error = failure.getCause(); }
        catch (java.util.concurrent.CancellationException failure) { error = failure; }
        recordCompletion(error);
        if (Thread.currentThread() != notifyingThread) terminalPublished.join();
    }

    public CompletableFuture<Object> startNode(C context) {
        try {
            return doStartNode(context);
        } catch (Throwable failure) {
            if (completeFailure(getFuture(), failure)) stopTasks();
            return getFuture();
        }
    }

    private CompletableFuture<Object> doStartNode(C context) {
        if (getFuture().isDone() || !lifecycle.begin()) {
            return getFuture();
        }
        nodeStartNanos = System.nanoTime();

        // Check condition (conditional execution)
        if (condition != null) {
            try {
                if (!runConditionWithContext(context)) {
                    lifecycle.markSkipped();
                    getFuture().complete(null);
                    return getFuture();
                }
            } catch (Throwable e) {
                log.error("DagFlow condition evaluation error for node [{}]", name, e);
                completeFailure(getFuture(), e);
                return getFuture();
            }
        }

        Context parentCtx = parentTraceContext != null ? parentTraceContext : Context.current();
        Span nodeSpan = DagFlowTracing.startNodeSpan(parentCtx, name, getCommandType());
        Context nodeContext = parentCtx.with(nodeSpan);
        activeSpan = nodeSpan;
        Duration effectiveTimeout = resolveTimeout();
        if (effectiveTimeout != null) {
            Runnable onTimeout = wrapContext(() -> {
                try {
                    if (getFuture().isDone() || lifecycle.isStopping()) return;
                    TimeoutException failure = new TimeoutException("Node timed out: " + name);
                    boolean hasFallback = instance != null && instance.hasFallback();
                    if (!lifecycle.claimTimeout(hasFallback, failure)) return;
                    stopTasks();
                    if (!hasFallback) getFuture().completeExceptionally(failure);
                    else startFallback(context, nodeContext, failure);
                } catch (Throwable failure) {
                    if (!completeFailure(getFuture(), failure)) completeFallbackFailure(failure);
                }
            });
            // The shared scheduler only triggers work; cancellation and listeners run off its thread.
            java.util.concurrent.Future<?> timeoutTask = getScheduler().schedule(() -> DagFlowExecutor.runControl(onTimeout),
                    durationNanos(effectiveTimeout), TimeUnit.NANOSECONDS);
            scheduledTasks.add(timeoutTask);
            if (getFuture().isDone() || lifecycle.isStopping()) timeoutTask.cancel(false);
        }

        Executor executor = getExecutor();

        try {
            if (this.instance instanceof BatchCommand) {
                dispatch(executor, nodeContext.wrap(() -> {
                    try {
                        try (Scope ignored = nodeSpan.makeCurrent()) {
                            this.batchExecute(context, nodeContext, nodeSpan);
                        }
                    } catch (Throwable failure) {
                        failBatch(context, nodeContext, failure);
                    }
                }));
            } else if (executor != null) {
                dispatch(executor, nodeContext.wrap(() -> {
                    try (Scope ignored = nodeSpan.makeCurrent()) {
                        this.execute(getFuture(), () -> this.instance.run(context), nodeSpan, context, true);
                    }
                }));
            } else {
                wrapContext(() -> {
                    try (Scope ignored = nodeSpan.makeCurrent()) {
                        this.execute(getFuture(), () -> this.instance.run(context), nodeSpan, context, true);
                    }
                }).run();
            }
        } catch (java.util.concurrent.RejectedExecutionException rejection) {
            handleRejection(context, nodeContext, rejection, getFuture(), true);
        }

        return getFuture();
    }

    /** Run an already-authorized fallback once, off the (possibly saturated) node executor. */
    private void startFallback(C context, Context nodeContext, Throwable cause) {
        try {
            DagFlowTracing.recordFallback(activeSpan, cause);
            emitEvent(DagFlowEvent.Type.FALLBACK, attemptCounter.get(), retryCounter.get(), null, true, cause, 0L);
            NodeTask fallbackTask = new NodeTask(wrapContext(nodeContext.wrap(() -> {
                try {
                    if (!getFuture().isDone()) {
                        Object fallbackValue = checkResult(instance.fallback(context, cause));
                        if (lifecycle.claimFallbackCompletion(true)) getFuture().complete(fallbackValue);
                    }
                } catch (Throwable failure) { completeFallbackFailure(failure); }
            })));
            tasks.add(fallbackTask);
            if (getFuture().isDone()) fallbackTask.stop();
            else Thread.startVirtualThread(fallbackTask);
        } catch (Throwable failure) { completeFallbackFailure(failure); }
    }

    private void completeFallbackFailure(Throwable failure) {
        if (lifecycle.claimFallbackCompletion(false)) getFuture().completeExceptionally(failure);
    }

    /** Fail the whole batch, or degrade it when the command defines a fallback. */
    private void failBatch(C context, Context nodeContext, Throwable error) {
        // A timeout or cancellation already owns the outcome when stopping.
        if (lifecycle.isStopping() || getFuture().isDone()) return;
        Throwable failure = error instanceof java.util.concurrent.CompletionException && error.getCause() != null
                ? error.getCause() : error;
        if (failure instanceof Error || executorClosed() || !instance.hasFallback()) {
            completeFailure(getFuture(), failure);
        } else if (lifecycle.claimFailureFallback(true, failure)) {
            stopTasks();
            startFallback(context, nodeContext, failure);
        }
    }

    /** True when the DAG executor or the underlying node pool has already been shut down. */
    private boolean executorClosed() {
        if (dagFlowExecutor != null && dagFlowExecutor.isClosed()) return true;
        return getExecutor() instanceof java.util.concurrent.ExecutorService service && service.isShutdown();
    }

    /** A bounded executor may reject submissions; degrade instead of failing when a fallback exists. */
    @SuppressWarnings("unchecked")
    private void handleRejection(C context, Context nodeContext, Throwable rejection,
                                 CompletableFuture<?> target, boolean allowFallback) {
        // While stopping, a timeout or cancellation already owns the outcome of this node.
        if (target.isDone() || lifecycle.isStopping()) return;
        // Rejection by a closed executor is misuse or shutdown, not overload: report it.
        if (allowFallback && !executorClosed() && instance != null
                && ((DagFlowCommand<C, ?>) instance).hasFallback()) {
            if (!lifecycle.claimFailureFallback(true, rejection)) return;
            log.warn("DagFlow node [{}] rejected by its executor, running fallback", name, rejection);
            startFallback(context, nodeContext, rejection);
            return;
        }
        completeFailure(target, rejection);
    }

    /**
     * 获取命令类型名称，用于 tracing attribute
     */
    public String getCommandType() {
        if (instance instanceof CompletionStageCommand) return "CompletionStageCommand";
        if (instance instanceof SyncCommand) return "SyncCommand";
        if (instance instanceof BatchCommand) return "BatchCommand";
        if (instance instanceof AsyncCommand) return "AsyncCommand";
        if (instance instanceof CalcCommand) return "CalcCommand";
        return "Unknown";
    }

    private Executor getExecutor() {
        if (executorOverride != null) {
            return executorOverride;
        }
        if (this.instance instanceof CompletionStageCommand<?, ?> stage) {
            Executor executor = stage.executor();
            return executor != null ? executor : dagFlowExecutor != null
                    ? dagFlowExecutor.asyncExecutor() : DagFlowDefaultExecutor.ASYNC_DEFAULT_EXECUTOR;
        }
        if (this.instance instanceof SyncCommand) {
            return dagFlowExecutor != null ? dagFlowExecutor.syncExecutor() : null;
        }
        if (this.instance instanceof BatchCommand) {
            Executor executor = ((BatchCommand<?, ?, ?>) this.instance).executor();
            if (executor == null) {
                executor = dagFlowExecutor != null ? dagFlowExecutor.asyncExecutor() : DagFlowDefaultExecutor.ASYNC_DEFAULT_EXECUTOR;
            }
            return executor;
        }
        Executor executor = null;
        if (this.instance instanceof AsyncCommand) {
            executor = ((AsyncCommand<?, ?>) this.instance).executor();
            if (executor == null) {
                executor = dagFlowExecutor != null ? dagFlowExecutor.asyncExecutor() : DagFlowDefaultExecutor.ASYNC_DEFAULT_EXECUTOR;
            }
        } else if (this.instance instanceof CalcCommand) {
            executor = ((CalcCommand<?, ?>) this.instance).executor();
            if (executor == null) {
                executor = dagFlowExecutor != null ? dagFlowExecutor.calcExecutor() : DagFlowDefaultExecutor.CALC_DEFAULT_EXECUTOR;
            }
        }
        return executor;
    }

    /**
     * Resolve effective timeout: builder-set timeout takes priority over command-declared timeout.
     */
    private Duration resolveTimeout() {
        if (this.timeout != null) return this.timeout;
        if (this.timeoutMillis > 0) return Duration.ofMillis(this.timeoutMillis);
        if (this.instance != null) return this.instance.timeout();
        return null;
    }

    private Duration resolveAttemptTimeout() {
        if (this.attemptTimeout != null) return this.attemptTimeout;
        if (this.instance != null) return this.instance.attemptTimeout();
        return null;
    }

    private ScheduledExecutorService getScheduler() {
        if (dagFlowExecutor != null) {
            return dagFlowExecutor.scheduler();
        }
        return DagFlowDefaultExecutor.SCHEDULER;
    }

    @SuppressWarnings("unchecked")
    private <R> void execute(CompletableFuture<R> future, Supplier<R> supplier, Span span, C context, boolean allowFallback) {
        if (future != getFuture()) future.whenComplete((value, error) -> {
            if (error == null) DagFlowTracing.endSpanOk(span);
            else DagFlowTracing.endSpanError(span, error);
        });
        emitEvent(DagFlowEvent.Type.START, 1, 0, null, false, null, 0L);
        attemptExecute(future, supplier, span, context, allowFallback, 0, null);
    }

    private <R> boolean completeAttempt(CompletableFuture<R> result, R value) {
        if (result == getFuture()) {
            value = (R) checkResult(value);
            if (!lifecycle.claimCompletion()) return false;
        } else if (lifecycle.isStopping()) {
            return false;
        }
        return result.complete(value);
    }

    private <R> void attemptExecute(CompletableFuture<R> future, Supplier<R> supplier, Span span, C context,
                                     boolean allowFallback, int attempt, Throwable lastException) {
        if (future.isDone() || lifecycle.isStopping()) return;
        Duration perAttemptTimeout = resolveAttemptTimeout();
        if (instance instanceof CompletionStageCommand) {
            attemptExecuteStage(future, supplier, span, context, allowFallback, attempt, perAttemptTimeout);
            return;
        }
        if (perAttemptTimeout != null && !perAttemptTimeout.isZero() && !perAttemptTimeout.isNegative()) {
            attemptExecuteSupervised(future, supplier, span, context, allowFallback, attempt, perAttemptTimeout);
            return;
        }
        try {
            if (attempt > 0) {
                log.warn("DagFlow node [{}] retry {}/{}", name, attempt, maxRetries);
            }
            attemptCounter.incrementAndGet();
            R result = supplier.get();
            if (!completeAttempt(future, result)) return;
        } catch (Throwable e) {
            handleAttemptFailure(future, supplier, span, context, allowFallback, attempt, e);
        }
    }

    private Object checkResult(Object value) {
        return value == null || resultType == null ? value : resultType.cast(value);
    }

    /** Supervise the attempt on the node's configured executor, preserving its concurrency and thread type. */
    private <R> void attemptExecuteSupervised(CompletableFuture<R> future, Supplier<R> supplier, Span span, C context,
                                             boolean allowFallback, int attempt, Duration timeout) {
        CompletableFuture<R> outcome = new CompletableFuture<>();
        Context traceContext = Context.current();
        NodeTask task = new NodeTask(wrapContext(traceContext.wrap(() -> {
            if (lifecycle.isStopping() || future.isDone() || outcome.isDone()) return;
            attemptCounter.incrementAndGet();
            try { outcome.complete(supplier.get()); }
            catch (Throwable failure) { outcome.completeExceptionally(failure); }
        })));
        tasks.add(task);
        observeAttempt(outcome, future, supplier, span, context, allowFallback, attempt, timeout, task::stop);
        if (lifecycle.isStopping() || future.isDone() || outcome.isDone()) task.stop();
        else task.run();
    }

    @SuppressWarnings("unchecked")
    private <R> void attemptExecuteStage(CompletableFuture<R> future, Supplier<R> supplier, Span span, C context,
                                         boolean allowFallback, int attempt, Duration timeout) {
        CompletableFuture<R> outcome = new CompletableFuture<>();
        java.util.concurrent.atomic.AtomicReference<java.util.concurrent.Future<?>> client = new java.util.concurrent.atomic.AtomicReference<>();
        Runnable cancelClient = () -> {
            java.util.concurrent.Future<?> stage = client.get();
            if (stage != null) stage.cancel(true);
        };
        observeAttempt(outcome, future, supplier, span, context, allowFallback, attempt, timeout, cancelClient);
        if (lifecycle.isStopping() || future.isDone() || outcome.isDone()) return;
        attemptCounter.incrementAndGet();
        try {
            java.util.concurrent.CompletionStage<R> stage = Objects.requireNonNull(
                    ((CompletionStageCommand<C, R>) instance).runAsync(context), "runAsync returned null");
            java.util.concurrent.Future<?> cancellable = stage instanceof java.util.concurrent.Future<?> original
                    ? original : stage.toCompletableFuture();
            client.set(cancellable);
            clientStages.add(cancellable);
            stage.whenComplete((value, error) -> {
                clientStages.remove(cancellable);
                if (error == null) outcome.complete(value);
                else outcome.completeExceptionally(unwrap(error));
            });
            if (lifecycle.isStopping() || future.isDone() || outcome.isDone()) cancelClient.run();
        } catch (Throwable failure) {
            outcome.completeExceptionally(failure);
        }
    }

    /** Successful blocking attempts stay on their worker; client callbacks and failures dispatch off event loops. */
    private <R> void observeAttempt(CompletableFuture<R> outcome, CompletableFuture<R> future, Supplier<R> supplier,
                                    Span span, C context, boolean allowFallback, int attempt, Duration timeout,
                                    Runnable cancelAttempt) {
        pendingAttempts.add(outcome);
        Context traceContext = Context.current();
        java.util.concurrent.atomic.AtomicReference<java.util.concurrent.Future<?>> timer = new java.util.concurrent.atomic.AtomicReference<>();
        outcome.whenComplete((value, error) -> {
            pendingAttempts.remove(outcome);
            java.util.concurrent.Future<?> watchdog = timer.get();
            if (watchdog != null) { watchdog.cancel(false); scheduledTasks.remove(watchdog); }
            if (error != null) cancelAttempt.run();
            NodeTask continuation = new NodeTask(wrapContext(traceContext.wrap(() -> {
                if (lifecycle.isStopping() || future.isDone()) return;
                try {
                    if (error == null) completeAttempt(future, value);
                    else handleAttemptFailure(future, supplier, span, context, allowFallback, attempt, unwrap(error));
                } catch (Throwable failure) { completeFailure(future, failure); }
            })));
            tasks.add(continuation);
            if (lifecycle.isStopping() || future.isDone()) continuation.stop();
            else if (error == null && !(instance instanceof CompletionStageCommand)) continuation.run();
            else {
                try { Thread.startVirtualThread(continuation); }
                catch (Throwable failure) { completeFailure(future, failure); }
            }
        });
        if (timeout != null) {
            try {
                if (timeout.isZero() || timeout.isNegative()) throw new IllegalArgumentException("attemptTimeout must be positive");
                java.util.concurrent.Future<?> watchdog = getScheduler().schedule(() -> DagFlowExecutor.runControl(() -> outcome.completeExceptionally(
                        new TimeoutException("Attempt " + (attempt + 1) + " timed out for node: " + name))),
                        durationNanos(timeout), TimeUnit.NANOSECONDS);
                timer.set(watchdog);
                scheduledTasks.add(watchdog);
                if (outcome.isDone()) { watchdog.cancel(false); scheduledTasks.remove(watchdog); }
            } catch (Throwable failure) { outcome.completeExceptionally(failure); }
        }
        if (lifecycle.isStopping() || future.isDone()) outcome.cancel(true);
    }

    private static long durationNanos(Duration duration) {
        try { return duration.toNanos(); }
        catch (ArithmeticException overflow) { return Long.MAX_VALUE; }
    }

    private static Throwable unwrap(Throwable failure) {
        while ((failure instanceof java.util.concurrent.CompletionException
                || failure instanceof java.util.concurrent.ExecutionException) && failure.getCause() != null) failure = failure.getCause();
        return failure;
    }

    private <R> boolean completeFailure(CompletableFuture<R> target, Throwable failure) {
        if (target == getFuture()) {
            if (!lifecycle.claimCompletion()) return false;
        } else if (lifecycle.isStopping()) return false;
        return target.completeExceptionally(failure);
    }

    private <R> void handleAttemptFailure(CompletableFuture<R> future, Supplier<R> supplier, Span span, C context,
                                          boolean allowFallback, int attempt, Throwable e) {
        if (future.isDone() || lifecycle.isStopping()) return;
        final Throwable failure = e;
        if (!(failure instanceof Error) && !lifecycle.isStopping() && !future.isDone() && attempt < maxRetries && retryWhen.test(failure)) {
            long delayMillis = retryDelay != null ? retryDelay.toMillis() : 0;
            if (retryBackoff != null) {
                delayMillis = retryBackoff.delay(attempt + 1).toMillis();
            } else if (exponentialBackoff) {
                long factor = 1L << Math.min(attempt, 30);
                delayMillis = delayMillis > Long.MAX_VALUE / factor ? Long.MAX_VALUE : delayMillis * factor;
            }
            if (lifecycle.isStopping() || future.isDone()) return;
            int retriesSoFar = retryCounter.incrementAndGet();
            DagFlowTracing.recordRetry(span, attempt + 2L);
            emitEvent(DagFlowEvent.Type.RETRY, attempt + 2, retriesSoFar, null, false, failure, 0L);
            Context retryContext = Context.current();
            Runnable next = wrapContext(() -> {
                try {
                    dispatch(getExecutor(), retryContext.wrap(() -> attemptExecute(future, supplier, span, context, allowFallback, attempt + 1, failure)));
                } catch (Throwable rejected) {
                    handleRejection(context, retryContext, rejected, future, allowFallback);
                }
            });
            java.util.concurrent.Future<?> retryTask = getScheduler().schedule(() -> DagFlowExecutor.runControl(next), delayMillis, TimeUnit.MILLISECONDS);
            scheduledTasks.add(retryTask);
            if (lifecycle.isStopping() || getFuture().isDone()) retryTask.cancel(false);
            return;
        }

        // A retry predicate may outlive the attempt: preserve timeout or cancellation ownership.
        if (future.isDone() || lifecycle.isStopping()) return;

        // All retries exhausted — try fallback
        Throwable finalException = failure;
        if (!(failure instanceof Error) && allowFallback && instance != null && ((DagFlowCommand<C, ?>) instance).hasFallback()) {
            if (!lifecycle.claimFailureFallback(false, failure)) return;
            DagFlowTracing.recordFallback(span, failure);
            emitEvent(DagFlowEvent.Type.FALLBACK, attemptCounter.get(), retryCounter.get(), null, true, failure, 0L);
            try {
                R fallbackResult = (R) checkResult(((DagFlowCommand<C, R>) instance).fallback(context, failure));
                if (lifecycle.claimFallbackCompletion(true)) future.complete(fallbackResult);
                log.info("DagFlow node [{}] fallback executed", name);
                return;
            } catch (Throwable fe) {
                log.error("DagFlow node [{}] fallback failed", name, fe);
                if (lifecycle.claimFallbackCompletion(false)) future.completeExceptionally(fe);
                return;
            }
        }

        // Failed
        log.error("DagFlow run error", finalException);
        completeFailure(future, finalException);
    }

    private static final class BatchPump {
        private final int limit;
        private int nextIndex;
        private int running;
        private boolean draining;
        private final boolean[] active;

        private BatchPump(int size, int maxConcurrency) {
            this.limit = maxConcurrency > 0 ? Math.min(maxConcurrency, Math.max(1, size)) : Integer.MAX_VALUE;
            this.active = new boolean[size];
        }
    }

    @SuppressWarnings("unchecked")
    <B extends BatchCommand<C, P, R>, P, R> void batchExecute(C context, Context nodeContext, Span nodeSpan) {
        emitEvent(DagFlowEvent.Type.START, 1, 0, null, false, null, 0L);
        B batchNode = (B) this.instance;
        Executor executor = getExecutor();
        BatchStrategy strategy = batchNode.batchStrategy();
        Set<P> params = batchNode.batchParam(context);
        nodeSpan.setAttribute(DagFlowTracing.ATTR_BATCH_SIZE, (long) params.size());
        if (!strategy.isAll() && !strategy.isPartial() && strategy.getRequiredCount() > params.size()) {
            throw new IllegalArgumentException("Batch required count exceeds parameter count");
        }
        List<Pair<P, CompletableFuture<R>>> items = new ArrayList<>();
        List<Span> itemSpans = new ArrayList<>();
        for (P param : params) {
            CompletableFuture<R> child = new CompletableFuture<>();
            children.add(child);
            items.add(Pair.of(param, child));
            Span itemSpan = DagFlowTracing.startBatchItemSpan(nodeContext, name, param);
            itemSpans.add(itemSpan);
            child.whenComplete((value, error) -> {
                if (error == null) DagFlowTracing.endSpanOk(itemSpan);
                else DagFlowTracing.endSpanError(itemSpan, error);
            });
        }
        AtomicInteger successes = new AtomicInteger();
        AtomicInteger finished = new AtomicInteger();
        java.util.concurrent.atomic.AtomicReference<Throwable> firstFailure = new java.util.concurrent.atomic.AtomicReference<>();
        BatchPump pump = new BatchPump(items.size(), maxConcurrency);
        for (int i = 0; i < items.size(); i++) {
            int index = i;
            items.get(i).getRight().whenComplete((value, error) -> {
                Throwable failure = error == null ? null : unwrap(error);
                if (failure != null) firstFailure.compareAndSet(null, failure);
                int successCount = failure == null ? successes.incrementAndGet() : successes.get();
                int completed = finished.incrementAndGet();
                try {
                    if (getFuture().isDone() || lifecycle.isStopping()) return;
                    if (failure instanceof Error) {
                        completeFailure(getFuture(), failure);
                    } else if (strategy.isAll() && failure != null) {
                        failBatch(context, nodeContext, failure);
                    } else if (!strategy.isAll() && !strategy.isPartial() && successCount >= strategy.getRequiredCount()) {
                        finishBatch(items, nodeSpan);
                    } else if (completed == items.size()) {
                        nodeSpan.setAttribute(DagFlowTracing.ATTR_BATCH_FAILED, (long) (items.size() - successes.get()));
                        if (firstFailure.get() == null || strategy.isPartial() && successes.get() > 0) {
                            finishBatch(items, nodeSpan);
                        } else {
                            failBatch(context, nodeContext, firstFailure.get());
                        }
                    }
                } finally {
                    synchronized (pump) {
                        if (pump.active[index]) { pump.active[index] = false; pump.running--; }
                    }
                    drainBatch(pump, items, itemSpans, batchNode, executor, context, nodeContext);
                }
            });
        }
        if (items.isEmpty()) finishBatch(items, nodeSpan);
        drainBatch(pump, items, itemSpans, batchNode, executor, context, nodeContext);
    }

    /** A bounded pump holds an item slot across its retries until the item's future settles. */
    private <P, R> void drainBatch(BatchPump pump, List<Pair<P, CompletableFuture<R>>> items, List<Span> itemSpans,
                                   BatchCommand<C, P, R> batchNode, Executor executor, C context, Context nodeContext) {
        synchronized (pump) {
            if (pump.draining) return;
            pump.draining = true;
        }
        while (true) {
            int index;
            synchronized (pump) {
                if (getFuture().isDone() || lifecycle.isStopping() || pump.running >= pump.limit || pump.nextIndex >= items.size()) {
                    pump.draining = false;
                    return;
                }
                index = pump.nextIndex++;
                pump.running++;
                pump.active[index] = true;
            }
            Pair<P, CompletableFuture<R>> item = items.get(index);
            Span itemSpan = itemSpans.get(index);
            CompletableFuture<R> child = item.getRight();
            try {
                dispatch(executor, nodeContext.with(itemSpan).wrap(() -> {
                    try (Scope ignored = itemSpan.makeCurrent()) {
                        attemptExecute(child, () -> batchNode.run(context, item.getLeft()), itemSpan, context, false, 0, null);
                    }
                }));
            } catch (Throwable failure) {
                child.completeExceptionally(failure);
            }
        }
    }

    /**
     * 收集已完成的子任务结果，取消未完成的，完成节点 Future
     */
    @SuppressWarnings("unchecked")
    private <P, R> void finishBatch(List<Pair<P, CompletableFuture<R>>> childFutures, Span nodeSpan) {
        if (getFuture().isDone()) {
            return;
        }
        Map<P, R> map = new HashMap<>();
        for (Pair<P, CompletableFuture<R>> pair : childFutures) {
            CompletableFuture<R> f = pair.getRight();
            if (f.isDone() && !f.isCompletedExceptionally() && !f.isCancelled()) {
                try {
                    map.put(pair.getLeft(), f.get());
                } catch (Throwable e) {
                    log.error("get future value error", e);
                    Thread.currentThread().interrupt();
                }
            }
        }
        Object result = checkResult(map);
        if (lifecycle.claimCompletion()) {
            cancelRemaining(childFutures);
            stopTasks();
            getFuture().complete(result);
        }
    }

    /**
     * 取消所有未完成的子任务
     */
    private <P, R> void cancelRemaining(List<Pair<P, CompletableFuture<R>>> childFutures) {
        for (Pair<P, CompletableFuture<R>> pair : childFutures) {
            CompletableFuture<R> f = pair.getRight();
            if (!f.isDone()) {
                f.cancel(true);
            }
        }
    }

    public void cancel() {
        if (!lifecycle.requestCancel()) return;
        stopTasks();
        if (future != null && !future.isCancelled() && !future.isDone() && !future.isCompletedExceptionally()) {
            log.info("DagFlow canceled: " + this.name);
            future.cancel(true);
        }
    }
}
