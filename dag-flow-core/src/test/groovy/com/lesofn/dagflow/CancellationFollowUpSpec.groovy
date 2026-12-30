package com.lesofn.dagflow

import com.lesofn.dagflow.api.AsyncCommand
import com.lesofn.dagflow.api.DagFlowCommand
import com.lesofn.dagflow.api.context.DagFlowContext
import com.lesofn.dagflow.error.DagFlowErrorHandler
import com.lesofn.dagflow.error.ErrorDecision
import com.lesofn.dagflow.exception.DagFlowBuildException
import com.lesofn.dagflow.executor.DagFlowExecutor
import com.lesofn.dagflow.executor.DagFlowExecutorConfig
import spock.lang.Specification
import spock.lang.Timeout

import java.time.Duration
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Function

@Timeout(30)
class CancellationFollowUpSpec extends Specification {

    static class Ctx extends DagFlowContext {}

    static class Value implements AsyncCommand<Ctx, Integer> {
        Integer run(Ctx context) { 42 }
    }

    static class NeedsValue implements AsyncCommand<Ctx, Integer> {
        Class<? extends DagFlowCommand<Ctx, ?>> dependNode() { Value }
        Integer run(Ctx context) { context.getResult(Value) }
    }

    static final Executor DIRECT_EXECUTOR = { Runnable task -> task.run() } as Executor

    static void sleepRestoringInterrupt(long millis) {
        try {
            Thread.sleep(millis)
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt()
            throw new IllegalStateException(e)
        }
    }

    static void ignoreInterrupts(long millis) {
        def end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis)
        while (System.nanoTime() < end) Thread.onSpinWait()
    }

    static void awaitUninterruptibly(CountDownLatch release) {
        while (true) {
            try {
                if (release.await(50, TimeUnit.MILLISECONDS)) return
            } catch (InterruptedException ignored) {
                // non-interruptible I/O keeps running
            }
        }
    }

    def 'node timeout on the caller thread returns the fallback without an interrupt flag'() {
        given:
        Thread.interrupted()
        def command = new AsyncCommand<Ctx, String>() {
            Executor executor() { CancellationFollowUpSpec.DIRECT_EXECUTOR }
            String run(Ctx c) { sleepRestoringInterrupt(2000); 'primary' }
            boolean hasFallback() { true }
            String fallback(Ctx c, Throwable cause) { 'backup' }
        }
        def builder = new JobBuilder<Ctx>().node('model', command).timeout(Duration.ofMillis(100))

        when:
        def result = builder.run(new Ctx()).getResult('model')

        then:
        result == 'backup'
        !Thread.interrupted()

        cleanup:
        builder.close()
    }

    def 'DAG timeout on the caller thread leaves no interrupt flag'() {
        given:
        Thread.interrupted()
        def builder = new JobBuilder<Ctx>().dagTimeout(Duration.ofMillis(100))
                .onError({ ctx, error -> ErrorDecision.IGNORE } as DagFlowErrorHandler<Ctx>)
                .node('slow', { Ctx c -> sleepRestoringInterrupt(2000); 1 } as Function, DIRECT_EXECUTOR)

        when:
        builder.run(new Ctx())

        then:
        !Thread.interrupted()

        cleanup:
        builder.close()
    }

    def 'timeout during a running fallback does not start a second fallback'() {
        given:
        def calls = new AtomicInteger()
        def command = new AsyncCommand<Ctx, String>() {
            String run(Ctx c) { throw new IllegalStateException('503') }
            boolean hasFallback() { true }
            String fallback(Ctx c, Throwable cause) {
                calls.incrementAndGet()
                sleepRestoringInterrupt(400)
                'backup'
            }
        }
        def builder = new JobBuilder<Ctx>().node('model', command).timeout(Duration.ofMillis(100))

        when:
        def result = builder.run(new Ctx()).getResult('model')

        then:
        result == 'backup'
        calls.get() == 1

        cleanup:
        builder.close()
    }

    def 'close does not wait on its own lock while a run submits more work'() {
        given:
        def started = new CountDownLatch(1)
        def builder = new JobBuilder<Ctx>()
                .node('first', { Ctx c -> started.countDown(); sleepRestoringInterrupt(300); 1 } as Function)
                .node('second', { Ctx c -> 2 } as Function).depend('first')
        def worker = Executors.newSingleThreadExecutor()
        def running = worker.submit({ -> builder.run(new Ctx()) } as Callable)
        assert started.await(2, TimeUnit.SECONDS)

        when:
        def begin = System.nanoTime()
        builder.close()
        def closeMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begin)
        running.get(2, TimeUnit.SECONDS)

        then:
        thrown(ExecutionException)
        closeMillis < 2000

        cleanup:
        worker.shutdownNow()
    }

    def 'close does not wait for abandoned work after the run has returned'() {
        given:
        def builder = new JobBuilder<Ctx>().dagTimeout(Duration.ofMillis(100))
                .node('stuck', { Ctx c -> ignoreInterrupts(6000); 1 } as Function)

        when:
        def begin = System.nanoTime()
        try {
            builder.run(new Ctx())
        } catch (ExecutionException ignored) {
        }
        builder.close()

        then:
        TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begin) < 2000
    }

    def 'a rolled back DynamicDag class node can be depended on later'() {
        given:
        def dag = new DynamicDag<Ctx>()

        when:
        dag.addNode(Value, 'missing')

        then:
        thrown(DagFlowBuildException)

        when:
        dag.addNode(NeedsValue)

        then:
        dag.run(new Ctx()).getResult(NeedsValue) == 42

        cleanup:
        dag.close()
    }

    def 'a cancel that arrives before the run has started still ends the run'() {
        given:
        def builder = new JobBuilder<Ctx>().node('x', { Ctx c -> 1 } as Function)
        def runner = new JobRunner<Ctx>()
        runner.cancel()

        when:
        runner.run(new Ctx(), builder.nodeFactory)

        then:
        thrown(ExecutionException)

        cleanup:
        builder.close()
    }

    def 'closing during startup never leaves a run waiting'() {
        given:
        def pool = Executors.newCachedThreadPool()

        when:
        def finished = (1..100).every {
            def builder = new JobBuilder<Ctx>()
            200.times { index -> builder.node('n' + index, { Ctx c -> 1 } as Function) }
            def running = pool.submit({ ->
                try { builder.run(new Ctx()) } catch (ExecutionException ignored) { }
                true
            } as Callable)
            def end = System.nanoTime() + new Random().nextInt(300_000)
            while (System.nanoTime() < end) Thread.onSpinWait()
            builder.close()
            running.get(3, TimeUnit.SECONDS)
        }

        then:
        finished

        cleanup:
        pool.shutdownNow()
    }

    def 'bounded executor rejection runs the node fallback'() {
        given:
        def pool = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<Runnable>(1), new ThreadPoolExecutor.AbortPolicy())
        def release = new CountDownLatch(1)
        pool.execute({ -> awaitUninterruptibly(release) } as Runnable)
        pool.execute({ -> awaitUninterruptibly(release) } as Runnable)
        def command = new AsyncCommand<Ctx, String>() {
            String run(Ctx c) { 'primary' }
            boolean hasFallback() { true }
            String fallback(Ctx c, Throwable cause) {
                cause instanceof RejectedExecutionException ? 'degraded' : 'unexpected'
            }
        }
        def builder = new JobBuilder<Ctx>()
                .executor(DagFlowExecutor.custom(new DagFlowExecutorConfig().asyncExecutor(pool)))
                .node('model', command)

        when:
        def result = builder.run(new Ctx()).getResult('model')

        then:
        result == 'degraded'

        cleanup:
        release.countDown()
        builder.close()
        pool.shutdownNow()
    }
}
