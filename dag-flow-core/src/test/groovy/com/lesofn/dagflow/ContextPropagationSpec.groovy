package com.lesofn.dagflow

import com.lesofn.dagflow.api.AsyncCommand
import com.lesofn.dagflow.api.BatchCommand
import com.lesofn.dagflow.api.CalcCommand
import com.lesofn.dagflow.api.SyncCommand
import com.lesofn.dagflow.api.context.DagFlowContext
import com.lesofn.dagflow.context.ContextPropagator
import org.slf4j.MDC
import spock.lang.Specification
import spock.lang.Timeout

import java.time.Duration
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Function

@Timeout(15)
class ContextPropagationSpec extends Specification {

    static class Ctx extends DagFlowContext {}

    static class ThreadHolder {
        static final ThreadLocal<String> TENANT = new ThreadLocal<>()
        static final ThreadLocal<List<String>> MUTABLE_LIST = new ThreadLocal<>()
    }

    def cleanup() {
        MDC.clear()
        ThreadHolder.TENANT.remove()
        ThreadHolder.MUTABLE_LIST.remove()
    }

    def 'MDC reaches async, sync, calc, batch and dependent nodes'() {
        given:
        def singleWorker = Executors.newSingleThreadExecutor()
        def batchCmd = new BatchCommand<Ctx, Integer, String>() {
            Set<Integer> batchParam(Ctx context) { [1, 2, 3] as LinkedHashSet }
            String run(Ctx context, Integer item) { "${MDC.get('traceId')}:${item}" }
        }

        when:
        MDC.put('traceId', 'trace-abc-1')
        def runner = new JobBuilder<Ctx>()
                .contextPropagator(ContextPropagator.mdc())
                .node('async', new AsyncCommand<Ctx, String>() {
                    String run(Ctx context) { MDC.get('traceId') }
                })
                .node('sync', new SyncCommand<Ctx, String>() {
                    String run(Ctx context) { MDC.get('traceId') }
                })
                .node('calc', new CalcCommand<Ctx, String>() {
                    java.util.concurrent.Executor executor() { singleWorker }
                    String run(Ctx context) { MDC.get('traceId') }
                })
                .node('batch', batchCmd)
                .node('downstream', { Ctx c ->
                    [c.getResult('async'), c.getResult('sync'), c.getResult('calc'), c.getResult('batch').values() as List, MDC.get('traceId')]
                } as Function).depend('async', 'sync', 'calc', 'batch')
                .run(new Ctx())

        then:
        runner.getResult('async') == 'trace-abc-1'
        runner.getResult('sync') == 'trace-abc-1'
        runner.getResult('calc') == 'trace-abc-1'
        runner.getResult('batch').size() == 3
        runner.getResult('batch').values().every { it.endsWith(':1') || it.endsWith(':2') || it.endsWith(':3') }
        runner.getResult('batch').values().every { it.startsWith('trace-abc-1:') }
        runner.getResult('downstream') == ['trace-abc-1', 'trace-abc-1', 'trace-abc-1', runner.getResult('downstream')[3], 'trace-abc-1']

        and: 'the caller MDC is untouched'
        MDC.get('traceId') == 'trace-abc-1'

        cleanup:
        singleWorker.shutdownNow()
    }

    def 'MDC is propagated to retries, conditions and fallbacks'() {
        given:
        def attempts = new AtomicInteger()
        def retryMdc = new CopyOnWriteArrayListSafe()

        when:
        MDC.put('traceId', 'trace-retry')
        def runner = new JobBuilder<Ctx>()
                .contextPropagator(ContextPropagator.mdc())
                .node('retry', new AsyncCommand<Ctx, String>() {
                    String run(Ctx context) {
                        retryMdc.add(MDC.get('traceId'))
                        if (attempts.incrementAndGet() < 3) throw new IllegalStateException('retry me')
                        'ok'
                    }

                    boolean hasFallback() { true }
                    String fallback(Ctx context, Throwable cause) { "should_not_fallback:${MDC.get('traceId')}" }
                }).retry(3, Duration.ofMillis(20))
                .node('fb', new AsyncCommand<Ctx, String>() {
                    String run(Ctx context) { throw new IllegalStateException('always fails') }
                    boolean hasFallback() { true }
                    String fallback(Ctx context, Throwable cause) { "fallback:${MDC.get('traceId')}:${cause.message}" }
                }).retry(1, Duration.ofMillis(10))
                .node('timeoutFb', new AsyncCommand<Ctx, String>() {
                    String run(Ctx context) { Thread.sleep(5000); 'late' }
                    boolean hasFallback() { true }
                    String fallback(Ctx context, Throwable cause) { "timeoutFb:${MDC.get('traceId')}" }
                }).timeout(Duration.ofMillis(100))
                .run(new Ctx())

        then:
        runner.getResult('retry') == 'ok'
        retryMdc.snapshot() == ['trace-retry', 'trace-retry', 'trace-retry']
        runner.getResult('fb') == 'fallback:trace-retry:always fails'
        runner.getResult('timeoutFb') == 'timeoutFb:trace-retry'

        cleanup:
        MDC.clear()
    }

    private static class CopyOnWriteArrayListSafe {
        private final List<String> values = Collections.synchronizedList(new ArrayList<String>())
        void add(String v) { values.add(v) }
        List<String> snapshot() { synchronized (values) { return List.copyOf(values) } }
    }

    static class UpVal implements AsyncCommand<Ctx, Integer> {
        Integer run(Ctx context) { 1 }
    }

    def 'timeout fallback and condition see caller MDC'() {
        given:
        def conditionGate = new java.util.concurrent.atomic.AtomicReference<String>()

        when:
        MDC.put('traceId', 'trace-timeout')
        def builder = new JobBuilder<Ctx>()
                .contextPropagator(ContextPropagator.mdc())
        builder.node('up', UpVal)
        builder.node('timeoutFb', new AsyncCommand<Ctx, String>() {
            String run(Ctx context) { Thread.sleep(5000); 'late' }
            boolean hasFallback() { true }
            String fallback(Ctx context, Throwable cause) { "timeoutFb:${MDC.get('traceId')}" }
        }).timeout(Duration.ofMillis(80))
        builder.node('cond', { Ctx c -> "cond:${MDC.get('traceId')}" } as Function)
                .dependIf(UpVal, { Ctx c -> conditionGate.set(MDC.get('traceId')); true } as java.util.function.Predicate)
        def runner = builder.run(new Ctx())

        then:
        runner.getResult('timeoutFb') == 'timeoutFb:trace-timeout'
        runner.getResult('cond') == 'cond:trace-timeout'
        conditionGate.get() == 'trace-timeout'

        cleanup:
        builder.close()
        MDC.clear()
    }

    def 'ThreadLocal propagator with copier and combine with MDC isolate node mutations'() {
        given:
        ThreadHolder.TENANT.set('tenant-A')
        ThreadHolder.MUTABLE_LIST.set(['base'])
        MDC.put('traceId', 'trace-combo')

        when:
        def prop = ContextPropagator.combine(
                ContextPropagator.mdc(),
                ContextPropagator.of(ThreadHolder.TENANT),
                new com.lesofn.dagflow.context.ThreadLocalContextPropagator<>(ThreadHolder.MUTABLE_LIST, { List<String> l -> new ArrayList<>(l) }))
        def runner = new JobBuilder<Ctx>().useVirtualThreads().contextPropagator(prop)
                .node('a', { Ctx c ->
                    ThreadHolder.MUTABLE_LIST.get().add('mutated-in-a')
                    "${ThreadHolder.TENANT.get()}|${MDC.get('traceId')}"
                } as Function)
                .node('b', { Ctx c ->
                    assert ThreadHolder.MUTABLE_LIST.get() == ['base']
                    [ThreadHolder.TENANT.get(), MDC.get('traceId')]
                } as Function).depend('a')
                .run(new Ctx())

        then:
        runner.getResult('a') == 'tenant-A|trace-combo'
        runner.getResult('b') == ['tenant-A', 'trace-combo']
        ThreadHolder.TENANT.get() == 'tenant-A'
        ThreadHolder.MUTABLE_LIST.get() == ['base']
        MDC.get('traceId') == 'trace-combo'

        cleanup:
        ThreadHolder.TENANT.remove()
        ThreadHolder.MUTABLE_LIST.remove()
        MDC.clear()
    }

    def 'worker thread pre-existing MDC and ThreadLocal are restored after node work'() {
        given:
        def worker = Executors.newSingleThreadExecutor()
        worker.submit({ ->
            MDC.put('worker', 'kept')
            ThreadHolder.TENANT.set('worker-tenant')
        } as Runnable).get(2, TimeUnit.SECONDS)

        when:
        MDC.put('traceId', 'caller-trace')
        ThreadHolder.TENANT.set('caller-tenant')
        def prop = ContextPropagator.combine(ContextPropagator.mdc(), ContextPropagator.of(ThreadHolder.TENANT))
        def builder = new JobBuilder<Ctx>().contextPropagator(prop)
        builder.node('n', new AsyncCommand<Ctx, String>() {
            java.util.concurrent.Executor executor() { worker }
            String run(Ctx context) { "${MDC.get('traceId')}:${MDC.get('worker')}:${ThreadHolder.TENANT.get()}" }
        })
        def runner = builder.run(new Ctx())

        then:
        runner.getResult('n') == 'caller-trace:null:caller-tenant'

        when: 'all node work has finished, the next task on the same worker sees the original values'
        def after = worker.submit({ -> "${MDC.get('traceId')}|${MDC.get('worker')}|${ThreadHolder.TENANT.get()}" } as Callable).get(2, TimeUnit.SECONDS)

        then:
        after == 'null|kept|worker-tenant'

        cleanup:
        builder.close()
        worker.shutdownNow()
        MDC.clear()
        ThreadHolder.TENANT.remove()
    }

    def 'concurrent runs with distinct MDC values do not leak into each other'() {
        given:
        MDC.clear()
        def builder = new JobBuilder<Ctx>().useVirtualThreads().contextPropagator(ContextPropagator.mdc())
        builder.node('first', { Ctx c -> Thread.sleep(20); MDC.get('traceId') } as Function)
        builder.node('second', { Ctx c -> Thread.sleep(10); MDC.get('traceId') } as Function).depend('first')

        when:
        def pool = Executors.newFixedThreadPool(8)
        def futures = (0..19).collect { i ->
            pool.submit({
                MDC.put('traceId', "trace-${i}")
                try {
                    def r = builder.run(new Ctx())
                    [r.getResult('first'), r.getResult('second')]
                } finally {
                    MDC.clear()
                }
            } as Callable)
        }
        def results = futures.collect { it.get(5, TimeUnit.SECONDS) }

        then:
        (0..<results.size()).every { idx -> results[idx] == ["trace-${idx}", "trace-${idx}"] }

        cleanup:
        pool.shutdownNow()
        builder.close()
    }

    def 'missing snapshot clears inherited worker MDC and restores it afterwards'() {
        given:
        def worker = Executors.newSingleThreadExecutor()
        worker.submit({ MDC.put('stale', 'old') } as Runnable).get(2, TimeUnit.SECONDS)

        when:
        MDC.clear()
        def builder = new JobBuilder<Ctx>().contextPropagator(ContextPropagator.mdc())
        builder.node('n', new AsyncCommand<Ctx, String>() {
            java.util.concurrent.Executor executor() { worker }
            String run(Ctx context) { "${MDC.get('traceId')}:${MDC.get('stale')}" }
        })
        def runner = builder.run(new Ctx())
        def after = worker.submit({ MDC.get('stale') } as Callable).get(2, TimeUnit.SECONDS)

        then:
        runner.getResult('n') == 'null:null'
        after == 'old'

        cleanup:
        builder.close()
        worker.shutdownNow()
    }
}
