package com.lesofn.dagflow

import com.lesofn.dagflow.api.AsyncCommand
import com.lesofn.dagflow.api.BatchCommand
import com.lesofn.dagflow.api.BatchStrategy
import com.lesofn.dagflow.api.context.DagFlowContext
import com.lesofn.dagflow.error.DagFlowErrorHandler
import com.lesofn.dagflow.error.ErrorDecision
import com.lesofn.dagflow.executor.DagFlowExecutor
import com.lesofn.dagflow.executor.DagFlowExecutorConfig
import com.lesofn.dagflow.tracing.DagFlowTracing
import io.opentelemetry.api.trace.Span
import io.opentelemetry.sdk.OpenTelemetrySdk
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter
import io.opentelemetry.sdk.trace.SdkTracerProvider
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor
import spock.lang.Specification
import spock.lang.Timeout

import java.time.Duration
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Function
import java.util.function.Predicate

/**
 * Cancellation and timeout regressions on default platform pools and user-supplied executors.
 * Most earlier cancellation tests used virtual threads only, which hid these failures.
 */
@Timeout(20)
class CancellationPlatformSpec extends Specification {

    static class Ctx extends DagFlowContext {}

    static class Value implements AsyncCommand<Ctx, Integer> {
        Integer run(Ctx context) { 42 }
    }

    /** Same-thread execution, equivalent to a saturated CallerRunsPolicy pool. */
    static final Executor DIRECT_EXECUTOR = { Runnable task -> task.run() } as Executor

    /** Models a blocking remote call that does not react to interruption. */
    static void awaitUninterruptibly(CountDownLatch release) {
        while (true) {
            try {
                if (release.await(50, TimeUnit.MILLISECONDS)) return
            } catch (InterruptedException ignored) {
                // non-interruptible I/O keeps running
            }
        }
    }

    def 'same-thread executor failure leaves the caller uninterrupted with IGNORE'() {
        given:
        Thread.interrupted()
        def release = new CountDownLatch(1)
        def builder = new JobBuilder<Ctx>()
                .onError({ ctx, error -> ErrorDecision.IGNORE } as DagFlowErrorHandler<Ctx>)
        builder.node('fail', { Ctx c -> throw new IllegalStateException('boom') } as Function, DIRECT_EXECUTOR)
        builder.node('slow', { Ctx c -> release.await(3, TimeUnit.SECONDS); 1 } as Function)

        when:
        def runner = builder.run(new Ctx())

        then:
        runner != null
        !Thread.currentThread().isInterrupted()

        cleanup:
        release.countDown()
        builder.close()
    }

    def 'saturated CallerRunsPolicy pool does not interrupt the caller thread'() {
        given:
        Thread.interrupted()
        def release = new CountDownLatch(1)
        def pool = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<Runnable>(1), new ThreadPoolExecutor.CallerRunsPolicy())
        pool.execute({ -> awaitUninterruptibly(release) } as Runnable)
        pool.execute({ -> awaitUninterruptibly(release) } as Runnable)
        def builder = new JobBuilder<Ctx>()
                .onError({ ctx, error -> ErrorDecision.IGNORE } as DagFlowErrorHandler<Ctx>)
                .executor(DagFlowExecutor.custom(new DagFlowExecutorConfig().calcExecutor(pool)))
        builder.node('fail', { Ctx c -> throw new IllegalStateException('boom') } as Function)

        when:
        def runner = builder.run(new Ctx())

        then:
        runner != null
        !Thread.currentThread().isInterrupted()

        cleanup:
        release.countDown()
        builder.close()
        pool.shutdownNow()
    }

    def 'ANY batch on a same-thread executor leaves no interrupt flag'() {
        given:
        Thread.interrupted()
        def command = new BatchCommand<Ctx, Integer, Integer>() {
            Set<Integer> batchParam(Ctx c) { [0, 1, 2] as LinkedHashSet }
            BatchStrategy batchStrategy() { BatchStrategy.ANY }
            Executor executor() { CancellationPlatformSpec.DIRECT_EXECUTOR }
            Integer run(Ctx c, Integer item) { item }
        }
        def builder = new JobBuilder<Ctx>().node('batch', command)

        when:
        def runner = builder.run(new Ctx())

        then:
        runner.getResult('batch') == [0: 0]
        !Thread.currentThread().isInterrupted()

        cleanup:
        builder.close()
    }

    def 'closing a builder cancels a run waiting for a retry'() {
        given:
        def attempted = new CountDownLatch(1)
        def retryScheduled = new CountDownLatch(1)
        def attempts = new AtomicInteger()
        def builder = new JobBuilder<Ctx>()
        builder.node('retry', { Ctx c ->
            attempted.countDown()
            if (attempts.getAndIncrement() == 0) throw new IllegalStateException('retry')
            1
        } as Function).retry(1, Duration.ofSeconds(5),
                { Throwable e -> retryScheduled.countDown(); true } as Predicate<Throwable>, false)
        def worker = Executors.newSingleThreadExecutor()

        when:
        def running = worker.submit({ -> builder.run(new Ctx()) } as Callable)
        assert attempted.await(2, TimeUnit.SECONDS)
        assert retryScheduled.await(2, TimeUnit.SECONDS)
        Thread.sleep(150)
        def start = System.nanoTime()
        builder.close()
        running.get(3, TimeUnit.SECONDS)

        then:
        thrown(ExecutionException)
        TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 3000

        cleanup:
        worker.shutdownNow()
    }

    def 'large batch completes on default platform pools'() {
        given:
        def command = new BatchCommand<Ctx, Integer, Integer>() {
            Set<Integer> batchParam(Ctx c) { (0..<2000).toSet() }
            BatchStrategy batchStrategy() { BatchStrategy.ALL }
            Integer run(Ctx c, Integer item) { item }
        }
        def builder = new JobBuilder<Ctx>().node('batch', command)

        when:
        def runner = builder.run(new Ctx())

        then:
        runner.getResult('batch').size() == 2000

        cleanup:
        builder.close()
    }

    def 'large DAG of lambda nodes completes on default platform pools'() {
        given:
        def builder = new JobBuilder<Ctx>()
        1200.times { index -> builder.node('node' + index, { Ctx c -> index } as Function) }

        when:
        def runner = builder.run(new Ctx())

        then:
        runner.getResult('node1199') == 1199

        cleanup:
        builder.close()
    }

    def 'batch timeout on platform pools reports TimeoutException'() {
        given:
        def release = new CountDownLatch(1)
        def command = new BatchCommand<Ctx, Integer, Integer>() {
            Set<Integer> batchParam(Ctx c) { [0, 1] as LinkedHashSet }
            BatchStrategy batchStrategy() { BatchStrategy.ALL }
            Integer run(Ctx c, Integer item) {
                awaitUninterruptibly(release)
                item
            }
        }
        def builder = new JobBuilder<Ctx>().node('batch', command).timeout(Duration.ofMillis(200))

        when:
        builder.run(new Ctx())

        then:
        def failure = thrown(ExecutionException)
        failure.cause instanceof TimeoutException

        cleanup:
        release.countDown()
        builder.close()
    }

    def 'batch timeout on platform pools still returns the fallback result'() {
        given:
        def release = new CountDownLatch(1)
        def command = new BatchCommand<Ctx, Integer, Integer>() {
            Set<Integer> batchParam(Ctx c) { [0, 1] as LinkedHashSet }
            BatchStrategy batchStrategy() { BatchStrategy.ALL }
            Integer run(Ctx c, Integer item) {
                awaitUninterruptibly(release)
                item
            }
            boolean hasFallback() { true }
            Map fallback(Ctx c, Throwable cause) {
                assert cause instanceof TimeoutException
                [7: 7]
            }
        }
        def builder = new JobBuilder<Ctx>().node('batch', command).timeout(Duration.ofMillis(200))

        when:
        def runner = builder.run(new Ctx())

        then:
        runner.getResult('batch') == [7: 7]

        cleanup:
        release.countDown()
        builder.close()
    }

    def 'timeout fallback runs on a virtual thread when a user pool is saturated'() {
        given:
        def release = new CountDownLatch(1)
        def pool = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<Runnable>())
        pool.execute({ -> awaitUninterruptibly(release) } as Runnable)
        pool.execute({ -> awaitUninterruptibly(release) } as Runnable)
        AsyncCommand<Ctx, String> command = new AsyncCommand<Ctx, String>() {
            String run(Ctx c) {
                awaitUninterruptibly(release)
                'primary'
            }
            boolean hasFallback() { true }
            String fallback(Ctx c, Throwable cause) { 'backup' }
        }
        def builder = new JobBuilder<Ctx>()
                .executor(DagFlowExecutor.custom(new DagFlowExecutorConfig().asyncExecutor(pool)))
                .node('model', command).timeout(Duration.ofMillis(200))
        def start = System.nanoTime()

        when:
        def runner = builder.run(new Ctx())

        then:
        runner.getResult('model') == 'backup'
        TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 2000

        cleanup:
        release.countDown()
        builder.close()
        pool.shutdownNow()
    }

    def 'retry restores the node span on the executing thread'() {
        given:
        def exporter = InMemorySpanExporter.create()
        def provider = SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(exporter)).build()
        DagFlowTracing.setOpenTelemetry(OpenTelemetrySdk.builder().setTracerProvider(provider).build())
        def spans = new ConcurrentLinkedQueue<Boolean>()
        def attempts = new AtomicInteger()
        def builder = new JobBuilder<Ctx>().node('retry', { Ctx c ->
            spans.add(Span.current().spanContext.isValid())
            if (attempts.getAndIncrement() == 0) throw new IllegalStateException('retry')
            1
        } as Function).retry(1, Duration.ofMillis(10))

        when:
        builder.run(new Ctx())

        then:
        attempts.get() == 2
        spans.size() == 2
        spans.every { it }

        cleanup:
        DagFlowTracing.setOpenTelemetry(null)
        builder.close()
    }

    def 'DAG timeout interrupts default platform pool work'() {
        given:
        def interrupted = new CountDownLatch(1)
        def paid = new AtomicBoolean()
        def builder = new JobBuilder<Ctx>().dagTimeout(Duration.ofMillis(150))
        builder.node('slow', { Ctx c ->
            try { Thread.sleep(5000) } catch (InterruptedException e) { interrupted.countDown(); throw e }
            1
        } as Function).node('pay', { Ctx c -> paid.set(true); 1 } as Function).depend('slow')

        when:
        builder.run(new Ctx())

        then:
        thrown(ExecutionException)
        interrupted.await(2, TimeUnit.SECONDS)
        !paid.get()

        cleanup:
        builder.close()
    }

    def 'DAG timeout returns promptly with a same-thread downstream node'() {
        given:
        def release = new CountDownLatch(1)
        def builder = new JobBuilder<Ctx>().dagTimeout(Duration.ofMillis(100))
        builder.node('first', { Ctx c -> 1 } as Function)
        builder.node('downstream', { Ctx c ->
            awaitUninterruptibly(release)
            2
        } as Function, DIRECT_EXECUTOR).depend('first')
        def start = System.nanoTime()

        when:
        builder.run(new Ctx())

        then:
        thrown(ExecutionException)
        TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 1500

        cleanup:
        release.countDown()
        builder.close()
    }

    def 'explicit cancellation interrupts work on a user-defined pool'() {
        given:
        def pool = Executors.newFixedThreadPool(2)
        def started = new CountDownLatch(1)
        def interrupted = new CountDownLatch(1)
        def context = new Ctx()
        def builder = new JobBuilder<Ctx>()
                .executor(DagFlowExecutor.custom(new DagFlowExecutorConfig().calcExecutor(pool)))
                .node('slow', { Ctx c ->
                    started.countDown()
                    try { Thread.sleep(5000) } catch (InterruptedException e) { interrupted.countDown(); throw e }
                    1
                } as Function)
        def worker = Executors.newSingleThreadExecutor()

        when:
        def running = worker.submit({ -> builder.run(context) } as Callable)
        assert started.await(2, TimeUnit.SECONDS)
        context.cancel()

        then:
        interrupted.await(2, TimeUnit.SECONDS)

        when:
        running.get(3, TimeUnit.SECONDS)

        then:
        thrown(ExecutionException)

        cleanup:
        worker.shutdownNow()
        builder.close()
        pool.shutdownNow()
    }

    def 'fail fast cancels unrelated work on default platform pools'() {
        given:
        def started = new CountDownLatch(1)
        def interrupted = new CountDownLatch(1)
        def builder = new JobBuilder<Ctx>().failFast(true)
                .node('slow', { Ctx c ->
                    started.countDown()
                    try { Thread.sleep(5000) } catch (InterruptedException e) { interrupted.countDown(); throw e }
                    1
                } as Function)
                .node('fail', { Ctx c ->
                    assert started.await(2, TimeUnit.SECONDS)
                    throw new IllegalStateException('fail fast')
                } as Function)

        when:
        builder.run(new Ctx())

        then:
        thrown(ExecutionException)
        interrupted.await(2, TimeUnit.SECONDS)

        cleanup:
        builder.close()
    }

    def 'ANY batch interrupts remaining items on default platform pools'() {
        given:
        def running = new CountDownLatch(3)
        def interrupted = new CountDownLatch(3)
        def command = new BatchCommand<Ctx, Integer, Integer>() {
            Set<Integer> batchParam(Ctx c) { [0, 1, 2, 3] as LinkedHashSet }
            BatchStrategy batchStrategy() { BatchStrategy.ANY }
            Integer run(Ctx c, Integer item) {
                if (item == 0) {
                    assert running.await(2, TimeUnit.SECONDS)
                    return item
                }
                running.countDown()
                try { Thread.sleep(5000) } catch (InterruptedException e) { interrupted.countDown(); throw e }
                item
            }
        }
        def builder = new JobBuilder<Ctx>().node('batch', command)

        when:
        def runner = builder.run(new Ctx())

        then:
        runner.getResult('batch') == [0: 0]
        interrupted.await(2, TimeUnit.SECONDS)

        cleanup:
        builder.close()
    }

    def 'skipped nodes are recorded as successful in replay'() {
        given:
        def builder = new JobBuilder<Ctx>().enableReplay()
                .node('conditional', { Ctx c -> 1 } as Function)
                .dependIf(Value, { Ctx c -> false } as Predicate)

        when:
        def runner = builder.run(new Ctx())

        then:
        runner.replayRecord.nodeRecords.find { it.nodeName == 'conditional' }.success

        cleanup:
        builder.close()
    }
}
