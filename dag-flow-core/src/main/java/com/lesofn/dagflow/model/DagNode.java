package com.lesofn.dagflow.model;

import com.lesofn.dagflow.api.AsyncCommand;
import com.lesofn.dagflow.api.BatchCommand;
import com.lesofn.dagflow.api.BatchStrategy;
import com.lesofn.dagflow.api.CalcCommand;
import com.lesofn.dagflow.api.DagFlowCommand;
import com.lesofn.dagflow.api.SyncCommand;
import com.lesofn.dagflow.api.context.DagFlowContext;
import com.lesofn.dagflow.executor.DagFlowDefaultExecutor;
import com.lesofn.dagflow.executor.DagFlowExecutor;
import com.lesofn.dagflow.replay.DagFlowReplayCollector;
import com.lesofn.dagflow.tracing.DagFlowTracing;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.tuple.Pair;
import org.jooq.lambda.fi.util.function.CheckedSupplier;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import java.util.function.Supplier;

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
     * 异步结果
     */
    private CompletableFuture<Object> future;

    /**
     * 执行器覆盖（如虚拟线程），优先级高于命令默认执行器
     */
    private Executor executorOverride;

    /**
     * 当前 DAG 的共享执行器；优先级低于 executorOverride，高于全局静态池
     */
    private DagFlowExecutor dagFlowExecutor;

    /**
     * 节点级超时（毫秒），0 表示不超时
     */
    private long timeoutMillis;

    /**
     * OTel 父上下文，由 JobRunner 在 run 时设置
     */
    private Context parentTraceContext;

    /**
     * Replay collector, set by JobRunner when replay is enabled
     */
    private DagFlowReplayCollector replayCollector;

    /**
     * Node-level timeout, set by builder. Takes priority over command's timeout().
     */
    private Duration timeout;

    /**
     * Maximum number of retries (0 = no retry).
     */
    private int maxRetries;

    /**
     * Delay between retries.
     */
    private Duration retryDelay;

    /**
     * Execution condition. If set and evaluates to false, node is skipped.
     */
    private Predicate<C> condition;

    /**
     * Whether this node was skipped due to condition evaluation.
     */
    private boolean skipped;

    private volatile boolean started;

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
        return this.depends.add(depend);
    }

    public boolean addDepends(Collection<DagNode<C, ?>> depends) {
        return this.depends.addAll(depends);
    }

    public boolean addDepends(DagNode<C, ?>[] depends) {
        return this.depends.addAll(Arrays.asList(depends));
    }

    /**
     * 初始化，以便Builder可以复用
     */
    public void init() {
        this.started = false;
        this.future = null;
        this.skipped = false;
    }

    /**
     * 获取getCompletableFuture 有可能没执行
     *
     * @return CompletableFuture
     */
    public CompletableFuture<Object> getFuture() {
        if (this.future == null) {
            this.future = new CompletableFuture<>();
        }
        return this.future;
    }

    public CompletableFuture<Object> startNode(C context) {
        if (getFuture().isDone()) {
            return getFuture();
        }
        if (started) {
            return getFuture();
        }
        this.started = true;

        // Check condition (conditional execution)
        if (condition != null) {
            try {
                if (!condition.test(context)) {
                    this.skipped = true;
                    getFuture().complete(null);
                    return getFuture();
                }
            } catch (Exception e) {
                log.error("DagFlow condition evaluation error for node [{}]", name, e);
                getFuture().completeExceptionally(e);
                return getFuture();
            }
        }

        Context parentCtx = parentTraceContext != null ? parentTraceContext : Context.current();
        Span nodeSpan = DagFlowTracing.startNodeSpan(parentCtx, name, getCommandType());
        Context nodeContext = parentCtx.with(nodeSpan);

        Executor executor = getExecutor();

        if (this.instance instanceof BatchCommand) {
            try (Scope ignored = nodeSpan.makeCurrent()) {
                this.batchExecute(context, nodeContext, nodeSpan);
            }
        } else if (executor != null) {
            executor.execute(nodeContext.wrap(() -> {
                try (Scope ignored = nodeSpan.makeCurrent()) {
                    this.execute(getFuture(), CheckedSupplier.unchecked(() -> this.instance.run(context)), nodeSpan, context, true);
                }
            }));
        } else {
            try (Scope ignored = nodeSpan.makeCurrent()) {
                this.execute(getFuture(), CheckedSupplier.unchecked(() -> this.instance.run(context)), nodeSpan, context, true);
            }
        }

        // Apply timeout
        Duration effectiveTimeout = resolveTimeout();
        if (effectiveTimeout != null) {
            getFuture().orTimeout(effectiveTimeout.toMillis(), TimeUnit.MILLISECONDS);
        }

        return getFuture();
    }

    /**
     * 获取命令类型名称，用于 tracing attribute
     */
    public String getCommandType() {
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

    private ScheduledExecutorService getScheduler() {
        if (dagFlowExecutor != null) {
            return dagFlowExecutor.scheduler();
        }
        return DagFlowDefaultExecutor.SCHEDULER;
    }

    @SuppressWarnings("unchecked")
    private <R> void execute(CompletableFuture<R> future, Supplier<R> supplier, Span span, C context, boolean allowFallback) {
        if (replayCollector != null) {
            replayCollector.onNodeStart(name);
        }
        attemptExecute(future, supplier, span, context, allowFallback, 0, null);
    }

    @SuppressWarnings("unchecked")
    private <R> void attemptExecute(CompletableFuture<R> future, Supplier<R> supplier, Span span, C context,
                                     boolean allowFallback, int attempt, Exception lastException) {
        try {
            if (attempt > 0) {
                log.warn("DagFlow node [{}] retry {}/{}", name, attempt, maxRetries);
            }
            R result = supplier.get();
            future.complete(result);
            DagFlowTracing.endSpanOk(span);
            if (replayCollector != null) {
                replayCollector.onNodeEnd(name, true, null);
            }
        } catch (Exception e) {
            final Exception failure = e;
            if (attempt < maxRetries) {
                long delayMillis = retryDelay != null ? retryDelay.toMillis() : 0;
                ScheduledExecutorService scheduler = getScheduler();
                if (delayMillis > 0 && scheduler != null) {
                    scheduler.schedule(() -> attemptExecute(future, supplier, span, context, allowFallback, attempt + 1, failure), delayMillis, TimeUnit.MILLISECONDS);
                } else if (scheduler != null) {
                    scheduler.schedule(() -> attemptExecute(future, supplier, span, context, allowFallback, attempt + 1, failure), 0, TimeUnit.MILLISECONDS);
                } else {
                    attemptExecute(future, supplier, span, context, allowFallback, attempt + 1, failure);
                }
                return;
            }

            // All retries exhausted — try fallback
            Exception finalException = failure;
            if (allowFallback && instance != null && ((DagFlowCommand<C, ?>) instance).hasFallback()) {
                try {
                    R fallbackResult = ((DagFlowCommand<C, R>) instance).fallback(context, failure);
                    future.complete(fallbackResult);
                    log.info("DagFlow node [{}] fallback executed", name);
                    DagFlowTracing.endSpanOk(span);
                    if (replayCollector != null) {
                        replayCollector.onNodeEnd(name, true, null);
                    }
                    return;
                } catch (Exception fe) {
                    log.error("DagFlow node [{}] fallback failed", name, fe);
                    finalException = fe;
                }
            }

            // Failed
            log.error("DagFlow run error", finalException);
            future.completeExceptionally(finalException);
            DagFlowTracing.endSpanError(span, finalException);
            if (replayCollector != null) {
                replayCollector.onNodeEnd(name, false, finalException);
            }
        }
    }

    @SuppressWarnings("unchecked")
    <B extends BatchCommand<C, P, R>, P, R> void batchExecute(C context, Context nodeContext, Span nodeSpan) {
        if (replayCollector != null) {
            replayCollector.onNodeStart(name);
        }
        B batchNode = (B) this.instance;
        Executor executor = getExecutor();
        BatchStrategy strategy = batchNode.batchStrategy();

        Set<P> batchParam = batchNode.batchParam(context);
        nodeSpan.setAttribute(DagFlowTracing.ATTR_BATCH_SIZE, (long) batchParam.size());

        // 校验策略：requiredCount 不能超过总参数数
        if (!strategy.isAll() && strategy.getRequiredCount() > batchParam.size()) {
            IllegalArgumentException ex = new IllegalArgumentException(
                    "BatchStrategy requiredCount(" + strategy.getRequiredCount() + ") > batchParam size(" + batchParam.size() + ")");
            getFuture().completeExceptionally(ex);
            DagFlowTracing.endSpanError(nodeSpan, ex);
            if (replayCollector != null) {
                replayCollector.onNodeEnd(name, false, ex);
            }
            return;
        }

        List<Pair<P, CompletableFuture<R>>> childFutures = new ArrayList<>();
        // 用于 ANY / AT_LEAST_N 策略计数
        AtomicInteger completedCount = new AtomicInteger(0);

        Duration effectiveTimeout = resolveTimeout();
        for (P p : batchParam) {
            CompletableFuture<R> itemFuture = new CompletableFuture<>();
            if (effectiveTimeout != null) {
                itemFuture.orTimeout(effectiveTimeout.toMillis(), TimeUnit.MILLISECONDS);
            }
            childFutures.add(Pair.of(p, itemFuture));

            Span itemSpan = DagFlowTracing.startBatchItemSpan(nodeContext, name, p);
            Context itemContext = nodeContext.with(itemSpan);

            if (executor != null) {
                executor.execute(itemContext.wrap(() -> {
                    try (Scope ignored = itemSpan.makeCurrent()) {
                        this.execute(itemFuture, CheckedSupplier.unchecked(() -> batchNode.run(context, p)), itemSpan, context, false);
                    }
                }));
            } else {
                try (Scope ignored = itemSpan.makeCurrent()) {
                    this.execute(itemFuture, CheckedSupplier.unchecked(() -> batchNode.run(context, p)), itemSpan, context, false);
                }
            }

            // 注册完成回调：用于 ANY / AT_LEAST_N 提前完成
            if (!strategy.isAll()) {
                itemFuture.whenComplete((result, error) -> {
                    if (error == null) {
                        int done = completedCount.incrementAndGet();
                        if (done >= strategy.getRequiredCount()) {
                            finishBatch(childFutures, nodeSpan);
                        }
                    }
                });
            }
        }

        if (strategy.isAll()) {
            // ALL 策略：等全部完成
            CompletableFuture.allOf(childFutures.stream().map(Pair::getRight).toArray(CompletableFuture[]::new)).exceptionally(e -> {
                getFuture().completeExceptionally(e);
                DagFlowTracing.endSpanError(nodeSpan, e);
                if (replayCollector != null) {
                    replayCollector.onNodeEnd(name, false, e);
                }
                return null;
            }).thenRun(() -> {
                if (childFutures.stream().map(Pair::getRight).noneMatch(CompletableFuture::isCompletedExceptionally)) {
                    finishBatch(childFutures, nodeSpan);
                }
            });
        } else {
            // ANY / AT_LEAST_N 策略：任一子任务异常也需要处理
            for (Pair<P, CompletableFuture<R>> pair : childFutures) {
                pair.getRight().whenComplete((result, error) -> {
                    if (error != null && !getFuture().isDone()) {
                        // 全部子任务完成/失败后仍未达标，则传播异常
                        boolean allDone = childFutures.stream().map(Pair::getRight)
                                .allMatch(f -> f.isDone() || f.isCancelled());
                        if (allDone && completedCount.get() < strategy.getRequiredCount()) {
                            getFuture().completeExceptionally(error);
                            cancelRemaining(childFutures);
                            DagFlowTracing.endSpanError(nodeSpan, error);
                            if (replayCollector != null) {
                                replayCollector.onNodeEnd(name, false, error);
                            }
                        }
                    }
                });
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
                } catch (Exception e) {
                    log.error("get future value error", e);
                    Thread.currentThread().interrupt();
                }
            }
        }
        if (getFuture().complete(map)) {
            cancelRemaining(childFutures);
            DagFlowTracing.endSpanOk(nodeSpan);
            if (replayCollector != null) {
                replayCollector.onNodeEnd(name, true, null);
            }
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
        if (future != null && !future.isCancelled() && !future.isDone() && !future.isCompletedExceptionally()) {
            log.info("DagFlow canceled: " + this.name);
            future.cancel(true);
        }
    }
}
