package com.lesofn.dagflow

import com.lesofn.dagflow.api.AsyncCommand
import com.lesofn.dagflow.api.context.DagFlowContext
import com.lesofn.dagflow.exception.DagFlowBuildException
import spock.lang.Specification
import spock.lang.Timeout
import java.time.Duration
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.Function

@Timeout(10)
class AssessmentRegressionSpec extends Specification {
    static class Ctx extends DagFlowContext {}
    static class Value implements AsyncCommand<Ctx, Integer> {
        int value = 42
        Value() {}
        Value(int value) { this.value = value }
        Integer run(Ctx context) { value }
    }

    def 'Error completes the DAG and retains replay in context'() {
        given:
        def builder = new JobBuilder<Ctx>().enableReplay()
        def context = new Ctx()
        builder.node('error', { Ctx c -> throw new StackOverflowError('test') } as Function)
        when:
        builder.run(context)
        then:
        def failure = thrown(ExecutionException)
        failure.cause instanceof StackOverflowError
        context.replayRecord != null
        cleanup:
        builder.close()
    }

    def 'rejected dependent submission completes instead of hanging'() {
        given:
        def executor = Executors.newSingleThreadExecutor()
        executor.shutdown()
        def builder = new JobBuilder<Ctx>()
        builder.node(Value).node('rejected', { Ctx c -> 1 } as Function, executor).depend(Value)
        when:
        builder.run(new Ctx())
        then:
        thrown(ExecutionException)
        cleanup:
        builder.close()
    }

    def 'DAG timeout interrupts work and prevents dependent side effects'() {
        given:
        def started = new CountDownLatch(1)
        def release = new CountDownLatch(1)
        def interrupted = new CountDownLatch(1)
        def paid = new AtomicBoolean()
        def builder = new JobBuilder<Ctx>().useVirtualThreads().dagTimeout(Duration.ofSeconds(3))
        builder.node('slow', { Ctx c ->
            started.countDown()
            try {
                release.await()
            } catch (InterruptedException e) {
                interrupted.countDown()
                Thread.currentThread().interrupt()
                throw e
            }
            1
        } as Function).node('pay', { Ctx c -> paid.set(true); 1 } as Function).depend('slow')
        def worker = Executors.newSingleThreadExecutor()
        def running = worker.submit({ -> builder.run(new Ctx()) } as Callable)
        // Only running work must be interrupted; a deadline may cancel an unstarted task.
        assert started.await(2, TimeUnit.SECONDS)

        when:
        running.get(5, TimeUnit.SECONDS)

        then:
        def failure = thrown(ExecutionException)
        failure.cause instanceof ExecutionException
        failure.cause.cause instanceof TimeoutException
        interrupted.await(2, TimeUnit.SECONDS)
        !paid.get()

        cleanup:
        running?.cancel(true)
        release.countDown()
        builder.close()
        worker.shutdownNow()
    }

    def 'duplicate lambda names fail at registration'() {
        given:
        def builder = new JobBuilder<Ctx>().node('same', { Ctx c -> 1 } as Function)
        when:
        builder.node('same', { Ctx c -> 2 } as Function)
        then:
        thrown(DagFlowBuildException)
        cleanup:
        builder.close()
    }

    def 'instance class lookup preserves registration order'() {
        given:
        def builder = new JobBuilder<Ctx>().node('first', new Value(1)).node('second', new Value(2))
        expect:
        builder.run(new Ctx()).getResult(Value) == 1
        cleanup:
        builder.close()
    }
    def 'timeout invokes fallback and stops retries with TIMEOUT replay'() {
        given:
        def interrupted = new CountDownLatch(1)
        def attempts = new java.util.concurrent.atomic.AtomicInteger()
        AsyncCommand<Ctx, String> command = new AsyncCommand<Ctx, String>() {
            String run(Ctx context) {
                attempts.incrementAndGet()
                try { Thread.sleep(5000) } catch (InterruptedException e) { interrupted.countDown(); throw e }
                'primary'
            }
            boolean hasFallback() { true }
            String fallback(Ctx context, Throwable cause) {
                assert cause instanceof TimeoutException
                'backup'
            }
        }
        def builder = new JobBuilder<Ctx>().useVirtualThreads().enableReplay()
                .node('model', command).timeout(Duration.ofMillis(100)).retry(10, Duration.ofMillis(10))
        when:
        def runner = builder.run(new Ctx())
        then:
        runner.getResult('model') == 'backup'
        interrupted.await(2, TimeUnit.SECONDS)
        attempts.get() == 1
        runner.replayRecord.nodeRecords[0].state == com.lesofn.dagflow.model.NodeState.TIMEOUT
        cleanup:
        builder.close()
    }

    def 'ANY batch interrupts remaining items'() {
        given:
        def running = new CountDownLatch(3)
        def interrupted = new CountDownLatch(3)
        def command = new com.lesofn.dagflow.api.BatchCommand<Ctx, Integer, Integer>() {
            Set<Integer> batchParam(Ctx context) { [0, 1, 2, 3] as LinkedHashSet }
            com.lesofn.dagflow.api.BatchStrategy batchStrategy() { com.lesofn.dagflow.api.BatchStrategy.ANY }
            Integer run(Ctx context, Integer item) {
                if (item == 0) {
                    assert running.await(2, TimeUnit.SECONDS)
                    return item
                }
                running.countDown()
                try { Thread.sleep(5000) } catch (InterruptedException e) { interrupted.countDown(); throw e }
                item
            }
        }
        def builder = new JobBuilder<Ctx>().useVirtualThreads().node('batch', command)
        when:
        def runner = builder.run(new Ctx())
        then:
        runner.getResult('batch') == [0: 0]
        interrupted.await(2, TimeUnit.SECONDS)
        cleanup:
        builder.close()
    }

    def 'batch parameter failures propagate from dependent nodes'() {
        given:
        def command = new com.lesofn.dagflow.api.BatchCommand<Ctx, Integer, Integer>() {
            Set<Integer> batchParam(Ctx context) { throw new IllegalArgumentException('bad params') }
            Integer run(Ctx context, Integer item) { item }
        }
        def builder = new JobBuilder<Ctx>().node(Value).node('batch', command).depend(Value)
        when:
        builder.run(new Ctx())
        then:
        def failure = thrown(ExecutionException)
        failure.cause instanceof IllegalArgumentException
        cleanup:
        builder.close()
    }

    def 'retry scheduler does not execute blocking retry work'() {
        given:
        def retried = new CountDownLatch(8)
        def release = new CountDownLatch(1)
        def builder = new JobBuilder<Ctx>().useVirtualThreads()
        8.times { index ->
            def attempts = new java.util.concurrent.atomic.AtomicInteger()
            builder.node('node' + index, { Ctx c ->
                if (attempts.getAndIncrement() == 0) throw new IllegalStateException('retry')
                retried.countDown()
                assert release.await(3, TimeUnit.SECONDS)
                1
            } as Function).retry(1, Duration.ofMillis(10))
        }
        def executor = Executors.newSingleThreadExecutor()
        when:
        def run = executor.submit({ -> builder.run(new Ctx()) } as Callable)
        then:
        retried.await(2, TimeUnit.SECONDS)
        when:
        release.countDown()
        then:
        run.get(3, TimeUnit.SECONDS) != null
        cleanup:
        release.countDown()
        executor.shutdownNow()
        builder.close()
    }

    def 'selective retry excludes argument errors'() {
        given:
        def attempts = new java.util.concurrent.atomic.AtomicInteger()
        def builder = new JobBuilder<Ctx>().node('bad', { Ctx c ->
            attempts.incrementAndGet()
            throw new IllegalArgumentException('input')
        } as Function).retry(3, Duration.ofMillis(10), { Throwable e -> e instanceof IOException }, true)
        when:
        builder.run(new Ctx())
        then:
        thrown(ExecutionException)
        attempts.get() == 1
        cleanup:
        builder.close()
    }

    def 'repeated conditions combine with AND and record SKIPPED'() {
        given:
        def builder = new JobBuilder<Ctx>().enableReplay().node('conditional', { Ctx c -> 1 } as Function)
                .dependIf(Value, { Ctx c -> false } as java.util.function.Predicate)
                .dependIf(Value, { Ctx c -> true } as java.util.function.Predicate)
        when:
        def runner = builder.run(new Ctx())
        then:
        runner.getResult('conditional') == null
        runner.replayRecord.nodeRecords.find { it.nodeName == 'conditional' }.state == com.lesofn.dagflow.model.NodeState.SKIPPED
        cleanup:
        builder.close()
    }

    static class ColdValue implements AsyncCommand<Ctx, Integer> {
        Integer run(Ctx context) { 7 }
    }

    def 'concurrent first class registration is safe'() {
        given:
        def ready = new CountDownLatch(16)
        def start = new CountDownLatch(1)
        def pool = Executors.newFixedThreadPool(16)
        when:
        def jobs = (0..<16).collect {
            pool.submit({ ->
                ready.countDown()
                assert start.await(2, TimeUnit.SECONDS)
                try (def builder = new JobBuilder<Ctx>()) {
                    return builder.node(ColdValue).run(new Ctx()).getResult(ColdValue)
                }
            } as Callable)
        }
        assert ready.await(2, TimeUnit.SECONDS)
        start.countDown()
        then:
        jobs.every { it.get(3, TimeUnit.SECONDS) == 7 }
        cleanup:
        start.countDown()
        pool.shutdownNow()
    }

    def 'two hundred closed builders do not accumulate owned threads'() {
        given:
        def ownedThreads = { Thread.getAllStackTraces().keySet().count { it.name.startsWith('dagflow_') } }
        def baseline = ownedThreads()
        when:
        200.times {
            try (def builder = new JobBuilder<Ctx>()) {
                builder.useVirtualThreads().node('value', { Ctx c -> 1 } as Function)
                        .retry(1, Duration.ofMillis(1)).run(new Ctx())
            }
        }
        then:
        ownedThreads() <= baseline + 1
    }

    def 'explicit context cancellation interrupts active work'() {
        given:
        def started = new CountDownLatch(1)
        def interrupted = new CountDownLatch(1)
        def context = new Ctx()
        def builder = new JobBuilder<Ctx>().useVirtualThreads().enableReplay().node('slow', { Ctx c ->
            started.countDown()
            try { Thread.sleep(5000) } catch (InterruptedException e) { interrupted.countDown(); throw e }
            1
        } as Function)
        builder.node('after', { Ctx c -> 2 } as Function).depend('slow')
        def pool = Executors.newSingleThreadExecutor()
        when:
        def running = pool.submit({ -> builder.run(context) } as Callable)
        assert started.await(2, TimeUnit.SECONDS)
        context.cancel()
        then:
        interrupted.await(2, TimeUnit.SECONDS)
        when:
        running.get(2, TimeUnit.SECONDS)
        then:
        thrown(ExecutionException)
        context.replayRecord.nodeRecords.every { it.state == com.lesofn.dagflow.model.NodeState.CANCELLED }
        cleanup:
        pool.shutdownNow()
        builder.close()
    }

    static class RequiresValue implements AsyncCommand<Ctx, Integer> {
        Class dependNode() { Value }
        Integer run(Ctx context) { context.getResult(Value) }
    }

    def 'DynamicDag respects command dependencies and replay configuration'() {
        given:
        def dag = new DynamicDag<Ctx>().enableReplay().addNode('requires', new RequiresValue())
        when:
        def runner = dag.run(new Ctx())
        then:
        runner.getResult('requires') == 42
        runner.replayRecord.nodeCount == 2
        cleanup:
        dag.close()
    }

    def 'fail fast cancels unrelated running nodes'() {
        given:
        def started = new CountDownLatch(1)
        def interrupted = new CountDownLatch(1)
        def builder = new JobBuilder<Ctx>().useVirtualThreads().failFast(true)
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

    def 'DAG timeout returns promptly even when the default pool is saturated'() {
        given:
        def processors = Runtime.runtime.availableProcessors()
        def count = processors + 1 + Math.max(1024, processors * 4) + 64
        def builder = new JobBuilder<Ctx>().dagTimeout(Duration.ofMillis(100))
        count.times { index ->
            builder.node('slow' + index, { Ctx c -> Thread.sleep(5000); 1 } as Function)
        }
        def start = System.nanoTime()
        when:
        builder.run(new Ctx())
        then:
        def failure = thrown(ExecutionException)
        failure.cause instanceof TimeoutException
        TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 2000
        cleanup:
        builder.close()
    }

}
