package com.lesofn.dagflow.spring.boot

import com.lesofn.dagflow.api.context.DagFlowContext
import com.lesofn.dagflow.executor.DagFlowExecutor
import com.lesofn.dagflow.listener.DagFlowListener
import com.lesofn.dagflow.listener.DagFlowEvent
import com.lesofn.dagflow.spring.boot.autoconfigure.DagFlowAutoConfiguration
import com.lesofn.dagflow.spring.boot.replay.DagFlowReplayStore
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import spock.lang.Specification
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Function

class RoadmapStarterSpec extends Specification {
    static class Ctx extends DagFlowContext {}
    def runner = new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(DagFlowAutoConfiguration))

    def 'factory automatically stores both successful and failed replays'() {
        expect:
        runner.withPropertyValues('dagflow.replay-enabled=true').run { context ->
            def factory = context.getBean(DagFlowJobBuilderFactory)
            def first = factory.newBuilder().node('ok', { Ctx c -> 42 } as Function)
            assert first.run(new Ctx()).getResult('ok') == 42
            first.close()
            def failed = factory.newBuilder().node('bad', { Ctx c -> throw new IllegalStateException('bad') } as Function)
            try { failed.run(new Ctx()); assert false } catch (ExecutionException expected) {}
            failed.close()
            def store = context.getBean(DagFlowReplayStore)
            assert store.size() == 2
            assert store.getAll().count { it.success } == 1
            assert !context.getBean(DagFlowExecutor).isClosed()
        }
    }

    def 'automatic saving can be disabled while recording remains enabled'() {
        expect:
        runner.withPropertyValues('dagflow.replay-enabled=true', 'dagflow.replay-auto-save=false').run { context ->
            def builder = context.getBean(DagFlowJobBuilderFactory).newBuilder().node('ok', { Ctx c -> 1 } as Function)
            assert builder.run(new Ctx()).replayRecord != null
            assert context.getBean(DagFlowReplayStore).size() == 0
            builder.close()
        }
    }

    def 'configured pools are shared across builders and closed when the Spring context ends'() {
        given:
        DagFlowExecutor managed
        ExecutorService pool

        when:
        runner.withPropertyValues('dagflow.executor.async-threads=2', 'dagflow.executor.calc-threads=1',
                'dagflow.executor.sync-threads=1', 'dagflow.executor.queue-capacity=3').run { context ->
            managed = context.getBean(DagFlowExecutor)
            pool = managed.calcExecutor()
            assert pool.corePoolSize == 1
            assert pool.queue.remainingCapacity() == 3
            def factory = context.getBean(DagFlowJobBuilderFactory)
            def one = factory.newBuilder().node('one', { Ctx c -> 1 } as Function)
            def two = factory.newBuilder().node('two', { Ctx c -> 2 } as Function)
            one.close()
            assert two.run(new Ctx()).getResult('two') == 2
            two.close()
            assert !managed.isClosed()
        }

        then:
        managed.isClosed()
        pool.isShutdown()
    }

    def 'custom executor bean takes precedence and listener beans are attached'() {
        given:
        def custom = DagFlowExecutor.virtualThreads()
        def ended = new AtomicInteger()
        DagFlowListener listener = { e -> if (e.type == DagFlowEvent.Type.END) ended.incrementAndGet() }

        expect:
        runner.withBean(DagFlowExecutor, { -> custom }).withBean(DagFlowListener, { -> listener }).run { context ->
            assert context.getBean(DagFlowExecutor).is(custom)
            def builder = context.getBean(DagFlowJobBuilderFactory).newBuilder().node('one', { Ctx c -> 1 } as Function)
            assert builder.run(new Ctx()).getResult('one') == 1
            builder.close()
            assert ended.get() == 1
        }

        cleanup:
        custom.close()
    }

    def 'default factory builders can call nested services with an enclosing DAG deadline'() {
        expect:
        runner.run { context ->
            def factory = context.getBean(DagFlowJobBuilderFactory)
            def price = factory.newBuilder().node('price', { Ctx c -> 42 } as Function)
            def product = factory.newBuilder().dagTimeout(java.time.Duration.ofSeconds(2))
                    .node('detail', { Ctx c -> price.run(new Ctx()).getResult('price') } as Function)
            assert product.run(new Ctx()).getResult('detail') == 42
            price.close()
            product.close()
        }
    }

    def 'closing Spring context cancels pending client stages and saves their replays'() {
        given:
        def worker = Executors.newSingleThreadExecutor()
        def stage = new CompletableFuture<String>()
        def invoked = new CountDownLatch(1)
        Future<?> running
        DagFlowReplayStore store

        when:
        runner.withPropertyValues('dagflow.replay-enabled=true').run { context ->
            store = context.getBean(DagFlowReplayStore)
            def builder = context.getBean(DagFlowJobBuilderFactory).newBuilder()
                    .stageNode('remote', { Ctx c -> invoked.countDown(); stage } as Function)
            running = worker.submit({ -> builder.run(new Ctx()) } as Callable)
            assert invoked.await(3, TimeUnit.SECONDS)
        }
        running.get(3, TimeUnit.SECONDS)

        then:
        thrown(ExecutionException)
        stage.isCancelled()
        store.size() == 1
        !store.getAll()[0].success

        cleanup:
        running?.cancel(true)
        worker.shutdownNow()
    }
}
