package com.lesofn.dagflow.executor;

import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Per-DAG executor configuration.
 * <p>
 * Provides isolated thread pools for async, CPU-bound and synchronous nodes,
 * avoiding the global mutable static pools used by the legacy
 * {@link DagFlowDefaultExecutor}.
 */
@Slf4j
public class DagFlowExecutor implements AutoCloseable {

    private record ExecutionScope(DagFlowExecutor executor, boolean deadlineBounded) {}
    private static final ThreadLocal<ExecutionScope> CURRENT = new ThreadLocal<>();

    // Control work must not compete with user work for virtual-thread carriers or scheduler threads.
    private static final ExecutorService CONTROL = Executors.newCachedThreadPool(
            Thread.ofPlatform().daemon(true).inheritInheritableThreadLocals(false).name("dagflow_control-", 0).factory());

    /** Dispatch timeout, retry and cancellation triggers to shared daemon platform workers. */
    public static void runControl(Runnable trigger) {
        CONTROL.execute(trigger);
    }

    private final AtomicBoolean nestedWarningLogged = new AtomicBoolean();

    /** Preserve the current executor and enclosing deadline while executing node work. */
    public Runnable contextualize(Runnable work) {
        return contextualize(work, false);
    }

    public Runnable contextualize(Runnable work, boolean deadlineBounded) {
        return () -> {
            ExecutionScope previous = CURRENT.get();
            boolean inherited = previous != null && previous.executor() == this && previous.deadlineBounded();
            CURRENT.set(new ExecutionScope(this, deadlineBounded || inherited));
            try { work.run(); }
            finally { if (previous == null) CURRENT.remove(); else CURRENT.set(previous); }
        };
    }

    /** Check a nested run with no deadline of its own. */
    public void checkNestedRun() {
        checkNestedRun(false);
    }

    /** Allow shared-platform nesting when either this run or its enclosing run has a DAG deadline. */
    public boolean checkNestedRun(boolean deadlineBounded) {
        ExecutionScope current = CURRENT.get();
        boolean inherited = current != null && current.executor() == this && current.deadlineBounded();
        if (current != null && current.executor() == this && !Thread.currentThread().isVirtual()) {
            if (!deadlineBounded && !inherited) {
                throw new com.lesofn.dagflow.exception.DagFlowBuildException(
                        "Nested DAG on the same platform executor requires dagTimeout on the inner or outer run");
            }
            if (nestedWarningLogged.compareAndSet(false, true)) {
                log.warn("Nested DAG shares a platform executor; its inner or enclosing DAG deadline bounds pool starvation");
            }
        }
        return inherited;
    }

    private ExecutorService asyncExecutor;
    private ExecutorService calcExecutor;
    private ExecutorService syncExecutor;
    private ScheduledExecutorService scheduler;
    private final List<ExecutorService> ownedExecutors;
    private boolean virtual;
    private boolean closed;
    private final Set<Runnable> closeActions = new HashSet<>();

    private DagFlowExecutor(ExecutorService asyncExecutor, ExecutorService calcExecutor,
                            ExecutorService syncExecutor, ScheduledExecutorService scheduler,
                            List<ExecutorService> ownedExecutors) {
        this.asyncExecutor = asyncExecutor;
        this.calcExecutor = calcExecutor;
        this.syncExecutor = syncExecutor;
        this.scheduler = scheduler;
        this.ownedExecutors = ownedExecutors;
    }

    /**
     * Create a fresh default executor with platform thread pools.
     * <p>
     * Each call returns a new instance, so different DAGs do not share pools.
     */
    public static DagFlowExecutor defaultExecutor() {
        return new DagFlowExecutor(null, null, null, null, new ArrayList<>());
    }

    /**
     * Create an executor backed by virtual threads for async/calc work.
     * Sync commands still run on a small platform thread pool to preserve
     * the "non-virtual" sync semantics.
     */
    public static DagFlowExecutor virtualThreads() {
        DagFlowExecutor executor = defaultExecutor();
        executor.virtual = true;
        return executor;
    }

    /**
     * Create an executor from a user-provided configuration.
     * Any missing executor is replaced by a freshly created default pool.
     * Pools supplied by the caller are never shut down by this executor.
     */
    public static DagFlowExecutor custom(DagFlowExecutorConfig config) {
        return new DagFlowExecutor(config.getAsyncExecutor(), config.getCalcExecutor(),
                config.getSyncExecutor(), null, new ArrayList<>());
    }

    /** Transfer ownership of configured pools, so closing this instance also closes them. */
    public static DagFlowExecutor owned(DagFlowExecutorConfig config) {
        java.util.Objects.requireNonNull(config, "config");
        List<ExecutorService> pools = new ArrayList<>();
        for (ExecutorService pool : new ExecutorService[]{config.getAsyncExecutor(), config.getCalcExecutor(), config.getSyncExecutor()}) {
            if (pool != null && !pools.contains(pool)) pools.add(pool);
        }
        return new DagFlowExecutor(config.getAsyncExecutor(), config.getCalcExecutor(), config.getSyncExecutor(), null, pools);
    }

    private static ExecutorService createDefaultAsyncExecutor() {
        int processors = Runtime.getRuntime().availableProcessors();
        ThreadPoolExecutor pool = new ThreadPoolExecutor(
                processors * 8, processors * 8, 60L, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(),
                Thread.ofPlatform().daemon(true).name("dagflow_async-", 0).factory(),
                new ThreadPoolExecutor.AbortPolicy());
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    private static ExecutorService createDefaultCalcExecutor() {
        int processors = Runtime.getRuntime().availableProcessors();
        ThreadPoolExecutor pool = new ThreadPoolExecutor(
                processors + 1, processors + 1, 60L, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(),
                Thread.ofPlatform().daemon(true).name("dagflow_calc-", 0).factory(),
                new ThreadPoolExecutor.AbortPolicy());
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    private static ExecutorService createDefaultSyncExecutor() {
        int processors = Runtime.getRuntime().availableProcessors();
        int poolSize = Math.max(2, processors);
        // Fixed-size pool starts threads on demand.
        ThreadPoolExecutor pool = new ThreadPoolExecutor(
                poolSize, poolSize, 60L, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(),
                Thread.ofPlatform().daemon(true).name("dagflow_sync-", 0).factory(),
                new ThreadPoolExecutor.AbortPolicy());
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    private static ScheduledExecutorService createDefaultScheduler() {
        ScheduledThreadPoolExecutor pool = new ScheduledThreadPoolExecutor(1,
                Thread.ofPlatform().daemon(true).name("dagflow_scheduler-", 0).factory());
        pool.setKeepAliveTime(60, TimeUnit.SECONDS);
        pool.allowCoreThreadTimeOut(true);
        pool.setRemoveOnCancelPolicy(true);
        pool.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        return pool;
    }

    public synchronized ExecutorService asyncExecutor() {
        if (asyncExecutor == null) {
            asyncExecutor = virtual ? Executors.newVirtualThreadPerTaskExecutor() : createDefaultAsyncExecutor();
            ownedExecutors.add(asyncExecutor);
            if (closed) asyncExecutor.shutdown();
        }
        return asyncExecutor;
    }

    public synchronized ExecutorService calcExecutor() {
        if (calcExecutor == null) {
            calcExecutor = virtual ? Executors.newVirtualThreadPerTaskExecutor() : createDefaultCalcExecutor();
            ownedExecutors.add(calcExecutor);
            if (closed) calcExecutor.shutdown();
        }
        return calcExecutor;
    }

    public synchronized ExecutorService syncExecutor() {
        if (syncExecutor == null) {
            syncExecutor = createDefaultSyncExecutor();
            ownedExecutors.add(syncExecutor);
            if (closed) syncExecutor.shutdown();
        }
        return syncExecutor;
    }

    /**
     * Scheduler used for non-blocking retry delays and future timeout tasks.
     */
    public synchronized ScheduledExecutorService scheduler() {
        if (scheduler == null) {
            scheduler = createDefaultScheduler();
            ownedExecutors.add(scheduler);
            if (closed) scheduler.shutdown();
        }
        return scheduler;
    }

    public synchronized boolean isClosed() {
        return closed;
    }

    /**
     * Register an action to run after shutdown finishes, including when pending work is discarded.
     * Actions run outside the executor lock and may be removed when their associated run finishes.
     *
     * @throws RejectedExecutionException if shutdown has already started
     */
    public synchronized void addCloseAction(Runnable action) {
        Objects.requireNonNull(action, "action");
        if (closed) throw new RejectedExecutionException("DagFlowExecutor is closed");
        closeActions.add(action);
    }

    /** Remove an action when its associated run no longer needs shutdown notification. */
    public synchronized void removeCloseAction(Runnable action) {
        closeActions.remove(action);
    }

    @Override
    public void close() {
        close(5, TimeUnit.SECONDS);
    }

    /**
     * Shut down owned pools, waiting at most the given time in total for running work,
     * then notify unfinished runs. Concurrent or repeated calls return once shutdown has started.
     * Caller-supplied pools remain open.
     */
    public void close(long timeout, TimeUnit unit) {
        Objects.requireNonNull(unit, "unit");
        List<ExecutorService> closing;
        synchronized (this) {
            if (closed) return;
            closed = true;
            closing = List.copyOf(ownedExecutors);
        }
        // Wait outside the lock: running work may still ask this instance for an executor.
        long deadline = System.nanoTime() + unit.toNanos(timeout);
        try {
            closing.forEach(ExecutorService::shutdown);
            for (ExecutorService executor : closing) {
                if (!executor.awaitTermination(deadline - System.nanoTime(), TimeUnit.NANOSECONDS)) {
                    executor.shutdownNow();
                }
            }
        } catch (InterruptedException e) {
            closing.forEach(ExecutorService::shutdownNow);
            Thread.currentThread().interrupt();
        } finally {
            List<Runnable> actions;
            synchronized (this) {
                actions = List.copyOf(closeActions);
                closeActions.clear();
            }
            for (Runnable action : actions) {
                try {
                    action.run();
                } catch (RuntimeException failure) {
                    log.warn("DagFlow executor close action failed", failure);
                }
            }
        }
    }
}
