package com.lesofn.dagflow

import com.lesofn.dagflow.api.*
import com.lesofn.dagflow.api.context.DagFlowContext
import com.lesofn.dagflow.context.ContextPropagator
import com.lesofn.dagflow.error.ErrorDecision
import com.lesofn.dagflow.exception.DagFlowBuildException
import com.lesofn.dagflow.exception.DagFlowCycleException
import com.lesofn.dagflow.executor.DagFlowExecutor
import com.lesofn.dagflow.executor.DagFlowExecutorConfig
import com.lesofn.dagflow.listener.DagFlowEvent
import com.lesofn.dagflow.model.NodeState
import spock.lang.Specification
import spock.lang.Timeout
import java.time.Duration
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Function

@Timeout(20)
class RoadmapP1Spec extends Specification {
    static class Ctx extends DagFlowContext {}

    def 'stages flatten and release a single worker needed by another root'() {
        given:
        def pool = Executors.newSingleThreadExecutor()
        def shared = DagFlowExecutor.custom(new DagFlowExecutorConfig().asyncExecutor(pool).calcExecutor(pool))
        def stage = new CompletableFuture<String>()
        def a = NodeRef.of('a', String)
        def builder = new JobBuilder<Ctx>().executor(shared)
                .stageNode(a, { Ctx c -> stage } as Function)
                .node('b', { Ctx c -> stage.complete('answer'); 2 } as Function)
                .node('downstream', { Ctx c -> c.getResult(a).toUpperCase() } as Function).depend(a)

        expect:
        builder.run(new Ctx()).getResult('downstream') == 'ANSWER'

        cleanup:
        builder.close()
        shared.close()
        pool.shutdownNow()
    }

    def 'stage failure retries then falls back once with original cause and caller context'() {
        given:
        def local = new ThreadLocal<String>()
        local.set('tenant')
        def attempts = new AtomicInteger()
        def fallbacks = new AtomicInteger()
        def command = new CompletionStageCommand<Ctx, String>() {
            CompletionStage<String> runAsync(Ctx c) {
                assert local.get() == 'tenant'
                attempts.incrementAndGet()
                CompletableFuture.failedFuture(new IllegalArgumentException('unavailable'))
            }
            boolean hasFallback() { true }
            String fallback(Ctx c, Throwable cause) {
                assert local.get() == 'tenant'
                assert cause instanceof IllegalArgumentException
                fallbacks.incrementAndGet()
                'backup'
            }
        }
        def builder = new JobBuilder<Ctx>().contextPropagator(ContextPropagator.of(local)).enableReplay()
                .node('stage', command).retry(2, RetryBackoff.exponential(Duration.ofMillis(1), Duration.ofMillis(4), 0))

        when:
        def runner = builder.run(new Ctx())

        then:
        runner.getResult('stage') == 'backup'
        attempts.get() == 3
        fallbacks.get() == 1
        runner.replayRecord.nodeRecords[0].degraded
        runner.replayRecord.nodeRecords[0].retryCount == 2

        cleanup:
        local.remove()
        builder.close()
    }

    def 'stage timeout cancels its client future and a fresh retry can succeed'() {
        given:
        def stuck = new CompletableFuture<String>()
        def called = new AtomicInteger()
        def builder = new JobBuilder<Ctx>().stageNode('remote', { Ctx c ->
            called.incrementAndGet() == 1 ? stuck : CompletableFuture.completedFuture('retry-ok')
        } as Function).attemptTimeout(Duration.ofMillis(80)).retry(1, Duration.ofMillis(1))

        when:
        def runner = builder.run(new Ctx())

        then:
        runner.getResult('remote') == 'retry-ok'
        stuck.isCancelled()
        called.get() == 2

        cleanup:
        builder.close()
    }

    def 'cancellation cancels a pending client stage and records one terminal outcome'() {
        given:
        def stage = new CompletableFuture<String>()
        def entered = new CountDownLatch(1)
        def context = new Ctx()
        def events = new ConcurrentLinkedQueue<DagFlowEvent>()
        def builder = new JobBuilder<Ctx>().listener({ e -> events.add(e) })
                .stageNode('remote', { Ctx c -> entered.countDown(); stage } as Function)
        def worker = Executors.newSingleThreadExecutor()
        def running = worker.submit({ -> builder.run(context) } as Callable)
        assert entered.await(3, TimeUnit.SECONDS)

        when:
        context.cancel()
        running.get(3, TimeUnit.SECONDS)

        then:
        thrown(ExecutionException)
        stage.isCancelled()
        events.count { it.type == DagFlowEvent.Type.END } == 1
        events.find { it.type == DagFlowEvent.Type.END }.state == NodeState.CANCELLED

        cleanup:
        running.cancel(true)
        builder.close()
        worker.shutdownNow()
    }

    def 'typed result registration rejects mismatched references and values'() {
        given:
        def number = NodeRef.of('number', Integer)
        def builder = new JobBuilder<Ctx>().node(number, { Ctx c -> 42 } as Function)

        expect:
        builder.run(new Ctx()).getResult(number) == 42

        when:
        builder.node('uses', { Ctx c -> 1 } as Function).depend(NodeRef.of('number', String))

        then:
        thrown(DagFlowBuildException)

        cleanup:
        builder.close()
    }

    def 'validate catches cycles before any business work and export escapes labels'() {
        given:
        def calls = new AtomicInteger()
        def command = new AsyncCommand<Ctx, String>() { String run(Ctx c) { calls.incrementAndGet(); 'ok' } }
        def builder = new JobBuilder<Ctx>().node('a', command)
                .node('b', command).dependOptional('a')
        def mermaid = builder.toMermaid()
        builder.node('a', command).depend('b')

        when:
        builder.validate()

        then:
        thrown(DagFlowCycleException)
        calls.get() == 0
        mermaid.contains('n0 -.-> n1')

        when:
        def escaped = new JobBuilder<Ctx>().node('bad"\n[x]', command).toMermaid()

        then:
        escaped.contains('#34;')
        escaped.contains('#10;')
        !escaped.contains('bad"')

        cleanup:
        builder.close()
    }

    def 'optional subtrees tolerate required ancestor failures and preserve ordering'() {
        given:
        def builder = new JobBuilder<Ctx>().failFast(true)
                .node('source', { Ctx c -> throw new IllegalStateException('optional source down') } as Function)
                .node('profile', { Ctx c -> 'no' } as Function).depend('source')
                .node('rank', { Ctx c -> c.getResult('profile') ?: 'default' } as Function).dependOptional('profile')

        expect:
        builder.run(new Ctx()).getResult('rank') == 'default'

        cleanup:
        builder.close()
    }

    def 'optional consumers still receive null when another consumer requires the same failed node'() {
        given:
        def builder = new JobBuilder<Ctx>().onError({ c, error -> ErrorDecision.IGNORE })
                .node('profile', { Ctx c -> throw new IllegalStateException('failed') } as Function)
                .node('optional', { Ctx c -> c.getResult('profile') ?: 'default' } as Function).dependOptional('profile')
                .node('required', { Ctx c -> 'unreachable' } as Function).depend('profile')

        expect:
        builder.run(new Ctx()).getResult('optional') == 'default'

        cleanup:
        builder.close()
    }

    def 'required dependency wins when the same edge is also optional in either order'() {
        given:
        def builder = new JobBuilder<Ctx>().node('a', { Ctx c -> throw new IllegalStateException('fail') } as Function)
                .node('b', { Ctx c -> 'should not start' } as Function)
        if (optionalFirst) builder.dependOptional('a').depend('a')
        else builder.depend('a').dependOptional('a')

        when:
        builder.run(new Ctx())

        then:
        thrown(ExecutionException)

        cleanup:
        builder.close()

        where:
        optionalFirst << [true, false]
    }

    def 'automatic replay sink receives completed records on success failure IGNORE and cancellation'() {
        given:
        def saved = new ConcurrentLinkedQueue()
        def context = new Ctx()
        def builder = new JobBuilder<Ctx>().replaySink({ replay -> saved.add(replay) })
                .node('n', { Ctx c -> if (fails) throw new IllegalStateException('fail'); 'ok' } as Function)
        if (ignore) builder.onError({ c, error -> ErrorDecision.IGNORE })

        when:
        try { builder.run(context) } catch (ExecutionException ignored) {}

        then:
        saved.size() == 1
        saved.peek().is(context.replayRecord)
        saved.peek().nodeRecords[0].state == (fails ? NodeState.FAILED : NodeState.SUCCESS)

        cleanup:
        builder.close()

        where:
        fails | ignore
        false | false
        true  | false
        true  | true
    }

    def 'broken replay sink cannot change a successful result'() {
        given:
        def builder = new JobBuilder<Ctx>().replaySink({ r -> throw new IllegalStateException('store down') })
                .node('x', { Ctx c -> 1 } as Function)

        expect:
        builder.run(new Ctx()).getResult('x') == 1

        cleanup:
        builder.close()
    }

    def 'bounded backoff caps exponential overflow and jitter stays within configured limits'() {
        given:
        def bounded = RetryBackoff.exponential(Duration.ofMillis(5), Duration.ofMillis(20), 0)
        def jittered = RetryBackoff.exponential(Duration.ofMillis(10), Duration.ofMillis(20), 0.5d)

        expect:
        (1..5).collect { bounded.delay(it).toMillis() } == [5, 10, 20, 20, 20]
        bounded.delay(Integer.MAX_VALUE) == Duration.ofMillis(20)
        (1..100).every { long nanos = jittered.delay(1).toNanos(); nanos >= 5_000_000L && nanos <= 15_000_000L }
        (1..100).every { jittered.delay(50).toNanos() <= 20_000_000L }
    }

    def 'nested runs can share an available platform pool when the #bounded run has a DAG deadline'() {
        given:
        def pool = Executors.newFixedThreadPool(4)
        def shared = DagFlowExecutor.custom(new DagFlowExecutorConfig().calcExecutor(pool))
        def inner = new JobBuilder<Ctx>().executor(shared).node('inner', { Ctx c -> 7 } as Function)
        def outer = new JobBuilder<Ctx>().executor(shared).node('outer', { Ctx c -> inner.run(new Ctx()).getResult('inner') } as Function)
        if (bounded == 'inner') inner.dagTimeout(Duration.ofSeconds(2))
        else outer.dagTimeout(Duration.ofSeconds(2))

        expect:
        outer.run(new Ctx()).getResult('outer') == 7

        cleanup:
        inner.close()
        outer.close()
        shared.close()
        pool.shutdownNow()

        where:
        bounded << ['inner', 'outer']
    }

    def 'a nested deadline bounds starvation when every shared worker is occupied by an outer node'() {
        given:
        def pool = Executors.newFixedThreadPool(2)
        def shared = DagFlowExecutor.custom(new DagFlowExecutorConfig().calcExecutor(pool))
        def entered = new CountDownLatch(2)
        def inner = new JobBuilder<Ctx>().executor(shared).dagTimeout(Duration.ofMillis(150))
                .node('inner', { Ctx c -> 1 } as Function)
        def outer = new JobBuilder<Ctx>().executor(shared)
        2.times { index ->
            outer.node('outer' + index, { Ctx c -> entered.countDown(); entered.await(); inner.run(new Ctx()) } as Function)
        }
        def worker = Executors.newSingleThreadExecutor()
        def running = worker.submit({ -> outer.run(new Ctx()) } as Callable)

        when:
        running.get(3, TimeUnit.SECONDS)

        then:
        def failure = thrown(ExecutionException)
        failure.cause instanceof ExecutionException
        Throwable root = failure
        while (root.cause != null) root = root.cause
        root instanceof TimeoutException

        cleanup:
        running.cancel(true)
        inner.close()
        outer.close()
        shared.close(0, TimeUnit.SECONDS)
        worker.shutdownNow()
        pool.shutdownNow()
    }

    def 'nested runs without an inner or enclosing DAG deadline are rejected'() {
        given:
        def pool = Executors.newFixedThreadPool(2)
        def shared = DagFlowExecutor.custom(new DagFlowExecutorConfig().calcExecutor(pool))
        def inner = new JobBuilder<Ctx>().executor(shared).node('inner', { Ctx c -> 1 } as Function)
        def outer = new JobBuilder<Ctx>().executor(shared).node('outer', { Ctx c -> inner.run(c) } as Function)

        when:
        outer.run(new Ctx())

        then:
        def failure = thrown(ExecutionException)
        failure.cause instanceof DagFlowBuildException
        failure.cause.message.contains('Nested DAG')

        cleanup:
        inner.close()
        outer.close()
        shared.close()
        pool.shutdownNow()
    }
}
