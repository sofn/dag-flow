package com.lesofn.dagflow

import com.lesofn.dagflow.api.AsyncCommand
import com.lesofn.dagflow.api.BatchCommand
import com.lesofn.dagflow.api.context.DagFlowContext
import com.lesofn.dagflow.executor.DagFlowExecutor
import com.lesofn.dagflow.executor.DagFlowExecutorConfig
import com.lesofn.dagflow.listener.DagFlowEvent
import com.lesofn.dagflow.model.DagNode
import com.lesofn.dagflow.model.NodeState
import com.lesofn.dagflow.tracing.DagFlowTracing
import io.opentelemetry.context.Context
import io.opentelemetry.sdk.OpenTelemetrySdk
import io.opentelemetry.sdk.trace.ReadWriteSpan
import io.opentelemetry.sdk.trace.ReadableSpan
import io.opentelemetry.sdk.trace.SdkTracerProvider
import io.opentelemetry.sdk.trace.SpanProcessor
import spock.lang.Specification
import spock.lang.Timeout

import java.time.Duration
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Function

@Timeout(20)
class ExecutionIsolationSpec extends Specification {
    static class Ctx extends DagFlowContext {}

    static class Waiting implements AsyncCommand<Ctx, String> {
        final CountDownLatch release = new CountDownLatch(1)
        String run(Ctx c) { release.await(); 'primary' }
        boolean hasFallback() { true }
        String fallback(Ctx c, Throwable cause) { 'backup' }
    }

    def 'attemptTimeout preserves the configured executor type and concurrency limit'() {
        given:
        def pool = Executors.newFixedThreadPool(3)
        def shared = DagFlowExecutor.custom(new DagFlowExecutorConfig().calcExecutor(pool))
        def active = new AtomicInteger()
        def peak = new AtomicInteger()
        def started = new AtomicInteger()
        def firstThree = new CountDownLatch(3)
        def fourth = new CountDownLatch(1)
        def release = new CountDownLatch(1)
        def virtual = new AtomicBoolean()
        def builder = new JobBuilder<Ctx>().executor(shared)
        30.times { index ->
            builder.node('n' + index, { Ctx c ->
                int count = started.incrementAndGet()
                if (count <= 3) firstThree.countDown()
                if (count == 4) fourth.countDown()
                peak.accumulateAndGet(active.incrementAndGet(), Math::max)
                virtual.compareAndSet(false, Thread.currentThread().isVirtual())
                try { release.await(); index }
                finally { active.decrementAndGet() }
            } as Function).attemptTimeout(Duration.ofSeconds(5))
        }
        def worker = Executors.newSingleThreadExecutor()
        def running = worker.submit({ -> builder.run(new Ctx()) } as Callable)
        assert firstThree.await(3, TimeUnit.SECONDS)

        when:
        boolean extraStarted = fourth.await(1, TimeUnit.SECONDS)
        release.countDown()
        def result = running.get(3, TimeUnit.SECONDS)

        then:
        !extraStarted
        peak.get() == 3
        !virtual.get()
        result.getResult('n29') == 29

        cleanup:
        release.countDown()
        running?.cancel(true)
        builder.close()
        shared.close(0, TimeUnit.SECONDS)
        worker.shutdownNow()
        pool.shutdownNow()
    }

    def 'a blocked timeout listener cannot delay another node sharing its scheduler'() {
        given:
        def shared = DagFlowExecutor.defaultExecutor()
        def listenerEntered = new CountDownLatch(1)
        def listenerRelease = new CountDownLatch(1)
        def command = new Waiting()
        def first = new JobBuilder<Ctx>().executor(shared).listener({ e ->
            if (e.type == DagFlowEvent.Type.FALLBACK) {
                listenerEntered.countDown()
                listenerRelease.await()
            }
        }).node('first', command).timeout(Duration.ofMillis(100))
        def second = new JobBuilder<Ctx>().executor(shared).node('second', command).timeout(Duration.ofMillis(100))
        def workers = Executors.newFixedThreadPool(2)
        def runningFirst = workers.submit({ -> first.run(new Ctx()) } as Callable)
        assert listenerEntered.await(3, TimeUnit.SECONDS)

        when:
        def runningSecond = workers.submit({ -> second.run(new Ctx()) } as Callable)
        def result = runningSecond.get(1, TimeUnit.SECONDS)

        then:
        result.getResult('second') == 'backup'
        !runningFirst.isDone()

        when:
        listenerRelease.countDown()

        then:
        runningFirst.get(3, TimeUnit.SECONDS).getResult('first') == 'backup'

        cleanup:
        listenerRelease.countDown()
        command.release.countDown()
        first.close()
        second.close()
        shared.close(0, TimeUnit.SECONDS)
        workers.shutdownNow()
    }

    def 'a blocked retry rejection listener cannot occupy the scheduler of another request'() {
        given:
        def shared = DagFlowExecutor.defaultExecutor()
        def submits = new AtomicInteger()
        Executor rejectRetry = { Runnable task ->
            if (submits.incrementAndGet() == 1) Thread.startVirtualThread(task)
            else throw new RejectedExecutionException('retry rejected')
        } as Executor
        def listenerEntered = new CountDownLatch(1)
        def listenerRelease = new CountDownLatch(1)
        def first = new JobBuilder<Ctx>().executor(shared).listener({ e ->
            if (e.type == DagFlowEvent.Type.FALLBACK) { listenerEntered.countDown(); listenerRelease.await() }
        }).node('retry', new AsyncCommand<Ctx, String>() {
            Executor executor() { rejectRetry }
            String run(Ctx c) { throw new IllegalStateException('retry me') }
            boolean hasFallback() { true }
            String fallback(Ctx c, Throwable cause) { 'backup' }
        }).retry(1, Duration.ofMillis(1))
        def slow = new Waiting()
        def second = new JobBuilder<Ctx>().executor(shared).node('second', slow).timeout(Duration.ofMillis(100))
        def workers = Executors.newFixedThreadPool(2)
        def runningFirst = workers.submit({ -> first.run(new Ctx()) } as Callable)
        assert listenerEntered.await(3, TimeUnit.SECONDS)

        when:
        def result = workers.submit({ -> second.run(new Ctx()) } as Callable).get(1, TimeUnit.SECONDS)

        then:
        result.getResult('second') == 'backup'
        !runningFirst.isDone()

        cleanup:
        listenerRelease.countDown()
        slow.release.countDown()
        first.close()
        second.close()
        shared.close(0, TimeUnit.SECONDS)
        workers.shutdownNow()
    }

    def 'a blocked cancellation listener cannot delay another DAG deadline in the JVM'() {
        given:
        def listenerEntered = new CountDownLatch(1)
        def listenerRelease = new CountDownLatch(1)
        def workRelease = new CountDownLatch(1)
        def first = new JobBuilder<Ctx>().dagTimeout(Duration.ofMillis(100)).listener({ e ->
            if (e.type == DagFlowEvent.Type.END) {
                listenerEntered.countDown()
                listenerRelease.await()
            }
        }).node('first', { Ctx c ->
            // Keep run() inside direct dispatch so it cannot race the JVM timer's cancellation callback.
            boolean interrupted = false
            while (true) {
                try { workRelease.await(); break }
                catch (InterruptedException ignored) { interrupted = true }
            }
            if (interrupted) Thread.currentThread().interrupt()
            1
        } as Function, { Runnable task -> task.run() } as Executor)
        def second = new JobBuilder<Ctx>().dagTimeout(Duration.ofMillis(100))
                .node('second', { Ctx c -> workRelease.await(); 2 } as Function)
        def workers = Executors.newFixedThreadPool(2)
        def runningFirst = workers.submit({ -> first.run(new Ctx()) } as Callable)
        assert listenerEntered.await(3, TimeUnit.SECONDS)
        def runningSecond = workers.submit({ -> second.run(new Ctx()) } as Callable)

        when:
        runningSecond.get(1, TimeUnit.SECONDS)

        then:
        def failure = thrown(ExecutionException)
        failure.cause instanceof ExecutionException
        failure.cause.cause instanceof TimeoutException
        !runningFirst.isDone()

        cleanup:
        listenerRelease.countDown()
        workRelease.countDown()
        first.close()
        second.close()
        workers.shutdownNow()
    }

    def 'throwing node and DAG span processors cannot suppress terminal events or results'() {
        given:
        def processor = new SpanProcessor() {
            void onStart(Context parent, ReadWriteSpan span) {}
            boolean isStartRequired() { false }
            void onEnd(ReadableSpan span) { throw new IllegalStateException('exporter failure') }
            boolean isEndRequired() { true }
        }
        def sdk = OpenTelemetrySdk.builder().setTracerProvider(SdkTracerProvider.builder().addSpanProcessor(processor).build()).build()
        DagFlowTracing.setOpenTelemetry(sdk)
        def shared = DagFlowExecutor.defaultExecutor()
        def command = new AsyncCommand<Ctx, String>() { String run(Ctx c) { 'value' } }
        def node = new DagNode<Ctx, AsyncCommand<Ctx, String>>('node', command)
        node.setDagFlowExecutor(shared)
        def context = new Ctx()
        def runner = new JobRunner<Ctx>()
        def workers = Executors.newSingleThreadExecutor()
        def running = workers.submit({ ->
            runner.run(context, [node], true, Duration.ofMillis(200))
            runner.getResult('node')
        } as Callable)

        expect:
        running.get(2, TimeUnit.SECONDS) == 'value'
        context.replayRecord.nodeRecords[0].state == NodeState.SUCCESS

        cleanup:
        // Release the baseline's missing notification so the regression never leaves a stuck test worker.
        def published = DagNode.getDeclaredField('terminalPublished')
        published.setAccessible(true)
        (published.get(node) as CompletableFuture).complete(null)
        DagFlowTracing.setOpenTelemetry(null)
        running?.cancel(true)
        shared.close(0, TimeUnit.SECONDS)
        workers.shutdownNow()
        sdk.close()
    }

    static class GatedResult extends CompletableFuture<Object> {
        final CountDownLatch completing = new CountDownLatch(1)
        final CountDownLatch release = new CountDownLatch(1)
        final CountDownLatch joining = new CountDownLatch(1)
        @Override boolean complete(Object value) {
            completing.countDown()
            boolean interrupted = false
            while (true) {
                try { release.await(); break }
                catch (InterruptedException ignored) { interrupted = true }
            }
            if (interrupted) Thread.currentThread().interrupt()
            super.complete(value)
        }
        @Override Object join() { joining.countDown(); super.join() }
    }

    def 'fail-fast cancellation waits for a claimed result to publish its END and replay state'() {
        given:
        def shared = DagFlowExecutor.defaultExecutor()
        def result = new GatedResult()
        def one = new DagNode<Ctx, AsyncCommand<Ctx, String>>('settling', new AsyncCommand<Ctx, String>() {
            String run(Ctx c) { 'decided' }
        })
        one.setFuture(result)
        one.setDagFlowExecutor(shared)
        def other = new Waiting()
        def two = new DagNode<Ctx, Waiting>('cancelled', other)
        two.setDagFlowExecutor(shared)
        def context = new Ctx()
        def runner = new JobRunner<Ctx>()
        runner.setFailFast(true)
        def workers = Executors.newSingleThreadExecutor()
        def running = workers.submit({ -> runner.run(context, [one, two], true, null) } as Callable)
        assert result.completing.await(3, TimeUnit.SECONDS)

        when:
        runner.cancel()

        then:
        result.joining.await(2, TimeUnit.SECONDS)
        !running.isDone()

        when:
        result.release.countDown()
        running.get(3, TimeUnit.SECONDS)

        then:
        thrown(ExecutionException)
        context.replayRecord.nodeRecords.find { it.nodeName == 'settling' }.state == NodeState.SUCCESS
        context.replayRecord.nodeRecords.find { it.nodeName == 'cancelled' }.state == NodeState.CANCELLED

        cleanup:
        result.release.countDown()
        other.release.countDown()
        runner.cancel()
        running?.cancel(true)
        shared.close(0, TimeUnit.SECONDS)
        workers.shutdownNow()
    }

    def 'ALL batch stops unstarted items on its first final failure (fallback=#fallback)'() {
        given:
        def calls = new AtomicInteger()
        def fallbacks = new AtomicInteger()
        boolean degrade = fallback
        def batch = new BatchCommand<Ctx, Integer, Integer>() {
            Set<Integer> batchParam(Ctx c) { (1..1000) as LinkedHashSet }
            Integer run(Ctx c, Integer item) {
                calls.incrementAndGet()
                if (item == 1) throw new IllegalStateException('first item failed')
                item
            }
            boolean hasFallback() { degrade }
            Map<Integer, Integer> fallback(Ctx c, Throwable cause) {
                fallbacks.incrementAndGet()
                [7: 7]
            }
        }
        def builder = new JobBuilder<Ctx>().node('batch', batch).maxConcurrency(1)
        def worker = Executors.newSingleThreadExecutor()

        when:
        def outcome = worker.submit({ ->
            try { builder.run(new Ctx()).getResult('batch') }
            catch (ExecutionException failure) { failure.cause }
        } as Callable).get(3, TimeUnit.SECONDS)

        then:
        calls.get() == 1
        fallback ? outcome == [7: 7] : outcome instanceof IllegalStateException
        fallbacks.get() == (fallback ? 1 : 0)

        cleanup:
        builder.close()
        worker.shutdownNow()

        where:
        fallback << [false, true]
    }

    def 'busy virtual thread carriers do not delay platform-pool #kind'() {
        given:
        def stop = new AtomicBoolean()
        int carriers = Runtime.runtime.availableProcessors()
        def busy = new CountDownLatch(carriers)
        def worker = Executors.newSingleThreadExecutor()
        def attempts = new AtomicInteger()
        def builder = new JobBuilder<Ctx>()
        if (kind == 'node timeout') {
            builder.node('x', { Ctx c -> Thread.sleep(10_000); 1 } as Function).timeout(Duration.ofMillis(100))
        } else if (kind == 'DAG timeout') {
            builder.node('x', { Ctx c -> Thread.sleep(10_000); 1 } as Function).dagTimeout(Duration.ofMillis(100))
        } else if (kind == 'retry') {
            builder.node('x', { Ctx c ->
                if (attempts.incrementAndGet() == 1) throw new IllegalStateException('retry me')
                1
            } as Function).retry(1, Duration.ofMillis(10))
        } else {
            builder.node('x', { Ctx c -> 1 } as Function).attemptTimeout(Duration.ofSeconds(5))
        }
        def hogs = (1..carriers).collect { Thread.startVirtualThread(new CarrierHog(stop, busy)) }
        assert busy.await(5, TimeUnit.SECONDS)
        def running = worker.submit({ ->
            try { builder.run(new Ctx()).getResult('x') }
            catch (ExecutionException failure) { failure.cause.class.simpleName }
        } as Callable)

        expect:
        running.get(2, TimeUnit.SECONDS) == expected

        cleanup:
        stop.set(true)
        hogs?.each { it.join(2000) }
        running?.cancel(true)
        builder.close()
        worker.shutdownNow()

        where:
        kind                 | expected
        'node timeout'       | 'TimeoutException'
        'DAG timeout'        | 'TimeoutException'
        'retry'              | 1
        'successful attempt' | 1
    }

    def 'attempt watchdog interrupts platform work even while virtual carriers are busy'() {
        given:
        def stop = new AtomicBoolean()
        int carriers = Runtime.runtime.availableProcessors()
        def busy = new CountDownLatch(carriers)
        def started = new CountDownLatch(1)
        def interrupted = new CountDownLatch(1)
        def builder = new JobBuilder<Ctx>().node('x', { Ctx c ->
            started.countDown()
            try { Thread.sleep(10_000); 1 }
            catch (InterruptedException cancelled) { interrupted.countDown(); throw cancelled }
        } as Function).attemptTimeout(Duration.ofMillis(100))
        def worker = Executors.newSingleThreadExecutor()
        def hogs = (1..carriers).collect { Thread.startVirtualThread(new CarrierHog(stop, busy)) }
        assert busy.await(5, TimeUnit.SECONDS)
        def running = worker.submit({ -> builder.run(new Ctx()) } as Callable)
        assert started.await(2, TimeUnit.SECONDS)

        expect:
        interrupted.await(2, TimeUnit.SECONDS)

        when:
        stop.set(true)
        hogs.each { it.join(2000) }
        running.get(2, TimeUnit.SECONDS)

        then:
        def failure = thrown(ExecutionException)
        failure.cause instanceof ExecutionException
        failure.cause.cause instanceof TimeoutException

        cleanup:
        stop.set(true)
        hogs?.each { it.join(2000) }
        running?.cancel(true)
        builder.close()
        worker.shutdownNow()
    }

    static class CarrierHog implements Runnable {
        final AtomicBoolean stop
        final CountDownLatch busy

        CarrierHog(AtomicBoolean stop, CountDownLatch busy) { this.stop = stop; this.busy = busy }

        void run() {
            busy.countDown()
            long deadline = System.nanoTime() + 8_000_000_000L
            while (!stop.get() && System.nanoTime() < deadline) Thread.onSpinWait()
        }
    }
}
