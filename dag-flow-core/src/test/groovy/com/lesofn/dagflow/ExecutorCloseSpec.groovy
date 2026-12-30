package com.lesofn.dagflow

import com.lesofn.dagflow.api.context.DagFlowContext
import com.lesofn.dagflow.executor.DagFlowExecutor
import com.lesofn.dagflow.executor.DagFlowExecutorConfig
import spock.lang.Specification
import spock.lang.Timeout
import spock.util.concurrent.PollingConditions

import java.time.Duration
import java.util.concurrent.Callable
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Function

@Timeout(15)
class ExecutorCloseSpec extends Specification {

    static class Ctx extends DagFlowContext {}

    static ThreadPoolExecutor singleCalcPool(DagFlowExecutor executor) {
        def pool = executor.calcExecutor() as ThreadPoolExecutor
        pool.corePoolSize = 1
        pool.maximumPoolSize = 1
        pool
    }

    def 'closing a shared executor ends a run waiting for a scheduled retry'() {
        given:
        def shared = DagFlowExecutor.defaultExecutor()
        def attempts = new AtomicInteger()
        def builder = new JobBuilder<Ctx>().executor(shared)
                .node('retry', { Ctx c -> attempts.incrementAndGet(); throw new IllegalStateException('503') } as Function)
                .retry(1, Duration.ofMinutes(1))
        def scheduler = shared.scheduler() as ScheduledThreadPoolExecutor
        def worker = Executors.newSingleThreadExecutor()
        def running = worker.submit({ -> builder.run(new Ctx()) } as Callable)
        new PollingConditions(timeout: 3).eventually { assert scheduler.queue.size() == 1 }

        when:
        shared.close()
        running.get(2, TimeUnit.SECONDS)

        then:
        def failure = thrown(ExecutionException)
        failure.cause instanceof ExecutionException
        failure.cause.cause instanceof CancellationException
        attempts.get() == 1

        cleanup:
        running?.cancel(true)
        worker?.shutdownNow()
        builder?.close()
        shared?.close(0, TimeUnit.MILLISECONDS)
    }

    def 'closing a shared executor ends a run whose queued node was discarded'() {
        given:
        def shared = DagFlowExecutor.defaultExecutor()
        def pool = singleCalcPool(shared)
        def release = new CountDownLatch(1)
        def occupied = new CountDownLatch(1)
        pool.execute({ -> occupied.countDown(); release.await(10, TimeUnit.SECONDS) } as Runnable)
        assert occupied.await(2, TimeUnit.SECONDS)
        def calls = new AtomicInteger()
        def builder = new JobBuilder<Ctx>().executor(shared)
                .node('queued', { Ctx c -> calls.incrementAndGet(); 42 } as Function)
        def worker = Executors.newSingleThreadExecutor()
        def running = worker.submit({ -> builder.run(new Ctx()) } as Callable)
        new PollingConditions(timeout: 3).eventually { assert pool.queue.size() == 1 }

        when:
        shared.close(0, TimeUnit.MILLISECONDS)
        running.get(2, TimeUnit.SECONDS)

        then:
        def failure = thrown(ExecutionException)
        failure.cause instanceof ExecutionException
        failure.cause.cause instanceof CancellationException
        calls.get() == 0
        pool.queue.empty

        cleanup:
        release?.countDown()
        running?.cancel(true)
        worker?.shutdownNow()
        builder?.close()
        shared?.close(0, TimeUnit.MILLISECONDS)
    }

    def 'closing a shared executor cancels its runs without closing caller-owned pools'() {
        given:
        def pool = Executors.newSingleThreadExecutor()
        def shared = DagFlowExecutor.custom(new DagFlowExecutorConfig().calcExecutor(pool))
        def started = new CountDownLatch(1)
        def release = new CountDownLatch(1)
        def builder = new JobBuilder<Ctx>().executor(shared)
                .node('running', { Ctx c -> started.countDown(); release.await(10, TimeUnit.SECONDS); 42 } as Function)
        def worker = Executors.newSingleThreadExecutor()
        def running = worker.submit({ -> builder.run(new Ctx()) } as Callable)
        assert started.await(2, TimeUnit.SECONDS)

        when:
        shared.close()
        running.get(2, TimeUnit.SECONDS)

        then:
        def failure = thrown(ExecutionException)
        failure.cause instanceof ExecutionException
        failure.cause.cause instanceof CancellationException
        !pool.isShutdown()
        pool.submit({ -> 7 } as Callable).get(2, TimeUnit.SECONDS) == 7

        cleanup:
        release?.countDown()
        running?.cancel(true)
        worker?.shutdownNow()
        builder?.close()
        shared?.close(0, TimeUnit.MILLISECONDS)
        pool?.shutdownNow()
    }

    def 'graceful executor close preserves a run that completes before its deadline'() {
        given:
        def shared = DagFlowExecutor.defaultExecutor()
        def pool = singleCalcPool(shared)
        def started = new CountDownLatch(1)
        def release = new CountDownLatch(1)
        def builder = new JobBuilder<Ctx>().executor(shared)
                .node('running', { Ctx c -> started.countDown(); release.await(10, TimeUnit.SECONDS); 42 } as Function)
        def workers = Executors.newFixedThreadPool(2)
        def running = workers.submit({ -> builder.run(new Ctx()) } as Callable)
        assert started.await(2, TimeUnit.SECONDS)
        def closing = workers.submit({ -> shared.close(5, TimeUnit.SECONDS) } as Callable)
        new PollingConditions(timeout: 3).eventually { assert pool.isShutdown() }

        when:
        release.countDown()

        then:
        running.get(2, TimeUnit.SECONDS).getResult('running') == 42
        closing.get(2, TimeUnit.SECONDS) == null

        cleanup:
        release?.countDown()
        running?.cancel(true)
        closing?.cancel(true)
        workers?.shutdownNow()
        builder?.close()
        shared?.close(0, TimeUnit.MILLISECONDS)
    }

    def 'an interrupted executor close still cancels discarded queued work'() {
        given:
        def shared = DagFlowExecutor.defaultExecutor()
        def pool = singleCalcPool(shared)
        def occupied = new CountDownLatch(1)
        def release = new CountDownLatch(1)
        pool.execute({ -> occupied.countDown(); release.await(10, TimeUnit.SECONDS) } as Runnable)
        assert occupied.await(2, TimeUnit.SECONDS)
        def builder = new JobBuilder<Ctx>().executor(shared).node('queued', { Ctx c -> 42 } as Function)
        def workers = Executors.newFixedThreadPool(2)
        def running = workers.submit({ -> builder.run(new Ctx()) } as Callable)
        new PollingConditions(timeout: 3).eventually { assert pool.queue.size() == 1 }
        def closing = workers.submit({ ->
            Thread.currentThread().interrupt()
            shared.close(5, TimeUnit.SECONDS)
            Thread.interrupted()
        } as Callable)

        when:
        running.get(2, TimeUnit.SECONDS)

        then:
        def failure = thrown(ExecutionException)
        failure.cause instanceof ExecutionException
        failure.cause.cause instanceof CancellationException
        closing.get(2, TimeUnit.SECONDS)
        pool.queue.empty

        cleanup:
        release?.countDown()
        running?.cancel(true)
        closing?.cancel(true)
        workers?.shutdownNow()
        builder?.close()
        shared?.close(0, TimeUnit.MILLISECONDS)
    }

    def 'removed close actions do not execute'() {
        given:
        def shared = DagFlowExecutor.defaultExecutor()
        def calls = new AtomicInteger()
        Runnable action = { -> calls.incrementAndGet() } as Runnable
        shared.addCloseAction(action)
        shared.removeCloseAction(action)

        when:
        shared.close()

        then:
        calls.get() == 0

        cleanup:
        shared?.close(0, TimeUnit.MILLISECONDS)
    }

    def 'a failing close action does not prevent remaining actions and actions run once'() {
        given:
        def shared = DagFlowExecutor.defaultExecutor()
        def calls = new AtomicInteger()
        shared.addCloseAction({ -> throw new IllegalStateException('callback failure') } as Runnable)
        shared.addCloseAction({ -> calls.incrementAndGet() } as Runnable)

        when:
        shared.close()
        shared.close()

        then:
        calls.get() == 1

        cleanup:
        shared?.close(0, TimeUnit.MILLISECONDS)
    }

    def 'close action registration is rejected once shutdown has begun'() {
        given:
        def shared = DagFlowExecutor.defaultExecutor()
        def pool = singleCalcPool(shared)
        def started = new CountDownLatch(1)
        def release = new CountDownLatch(1)
        pool.execute({ -> started.countDown(); release.await(10, TimeUnit.SECONDS) } as Runnable)
        assert started.await(2, TimeUnit.SECONDS)
        def worker = Executors.newSingleThreadExecutor()
        def closing = worker.submit({ -> shared.close(5, TimeUnit.SECONDS) } as Callable)
        new PollingConditions(timeout: 3).eventually { assert pool.isShutdown() }

        when:
        shared.addCloseAction({ -> } as Runnable)

        then:
        thrown(RejectedExecutionException)

        cleanup:
        release?.countDown()
        closing?.get(2, TimeUnit.SECONDS)
        worker?.shutdownNow()
        shared?.close(0, TimeUnit.MILLISECONDS)
    }
}
