package com.lesofn.dagflow.executor;


import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;

/**
 * Per-DAG executor configuration.
 * <p>
 * Provides isolated thread pools for async, CPU-bound and synchronous nodes,
 * avoiding the global mutable static pools used by the legacy
 * {@link DagFlowDefaultExecutor}.
 */
public class DagFlowExecutor implements AutoCloseable {

    private ExecutorService asyncExecutor;
    private ExecutorService calcExecutor;
    private ExecutorService syncExecutor;
    private ScheduledExecutorService scheduler;
    private final List<ExecutorService> ownedExecutors;
    private boolean virtual;
    private boolean closed;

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

    @Override
    public void close() {
        close(5, TimeUnit.SECONDS);
    }

    /** Shut down owned pools, waiting at most the given time in total for running work. */
    public void close(long timeout, TimeUnit unit) {
        List<ExecutorService> closing;
        synchronized (this) {
            closed = true;
            closing = ownedExecutors.stream().filter(executor -> !executor.isShutdown()).toList();
            closing.forEach(ExecutorService::shutdown);
        }
        // Wait outside the lock: running work may still ask this instance for an executor.
        long deadline = System.nanoTime() + unit.toNanos(timeout);
        for (ExecutorService executor : closing) {
            try {
                if (!executor.awaitTermination(deadline - System.nanoTime(), TimeUnit.NANOSECONDS)) {
                    executor.shutdownNow();
                }
            } catch (InterruptedException e) {
                closing.forEach(ExecutorService::shutdownNow);
                Thread.currentThread().interrupt();
                return;
            }
        }
    }
}
