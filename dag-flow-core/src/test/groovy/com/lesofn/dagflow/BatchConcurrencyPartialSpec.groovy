package com.lesofn.dagflow

import com.lesofn.dagflow.api.BatchCommand
import com.lesofn.dagflow.api.BatchStrategy
import com.lesofn.dagflow.api.context.DagFlowContext
import com.lesofn.dagflow.exception.DagFlowBuildException
import spock.lang.Specification
import spock.lang.Timeout

import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.stream.Collectors

@Timeout(20)
class BatchConcurrencyPartialSpec extends Specification {

    static class Ctx extends DagFlowContext {
        Set<Long> items
    }

    static class TrackingBatch implements BatchCommand<Ctx, Long, String> {
        final Set<Long> params
        final BatchStrategy strategy
        final AtomicInteger inFlight = new AtomicInteger()
        final AtomicInteger maxInFlight = new AtomicInteger()
        final AtomicInteger started = new AtomicInteger()
        final Set<Long> failing = Set.of()
        final long sleepMs
        final CountDownLatch gate
        final Executor exec

        TrackingBatch(Set<Long> params, BatchStrategy strategy, Set<Long> failing = Set.of(),
                      long sleepMs = 10, CountDownLatch gate = null, Executor exec = null) {
            this.params = params
            this.strategy = strategy
            this.failing = failing
            this.sleepMs = sleepMs
            this.gate = gate
            this.exec = exec
        }

        Set<Long> batchParam(Ctx context) { params }
        BatchStrategy batchStrategy() { strategy }
        Executor executor() { exec }

        String run(Ctx context, Long item) throws Exception {
            started.incrementAndGet()
            int now = inFlight.incrementAndGet()
            maxInFlight.updateAndGet { prev -> Math.max(prev, now) }
            try {
                if (gate != null && item.longValue() >= 1000L) {
                    gate.await(5, TimeUnit.SECONDS)
                } else if (sleepMs > 0) {
                    Thread.sleep(sleepMs)
                }
                if (failing.contains(item)) throw new IllegalStateException('item failed: ' + item)
                "ok-${item}".toString()
            } finally {
                inFlight.decrementAndGet()
            }
        }
    }

    static Set<Long> range(long n) {
        (0L..<n).collect { it as Long } as LinkedHashSet
    }

    def 'maxConcurrency caps in-flight batch items on virtual threads'() {
        given:
        def batch = new TrackingBatch(range(200), BatchStrategy.ALL, Set.of(), 15)

        when:
        def builder = new JobBuilder<Ctx>().useVirtualThreads()
        builder.node('batch', batch).maxConcurrency(20)
        def runner = builder.run(new Ctx(items: range(200)))

        then:
        runner.getResult('batch').size() == 200
        batch.maxInFlight.get() <= 20
        batch.maxInFlight.get() >= 2

        cleanup:
        builder.close()
    }

    def 'maxConcurrency caps in-flight items on custom platform pool and preserves per-item MDC-free results'() {
        given:
        def pool = Executors.newFixedThreadPool(64)
        def batch = new TrackingBatch(range(80), BatchStrategy.ALL, Set.of(), 10, null, pool)

        when:
        def builder = new JobBuilder<Ctx>()
        builder.node('batch', batch).maxConcurrency(7)
        def runner = builder.run(new Ctx())

        then:
        runner.getResult('batch').size() == 80
        batch.maxInFlight.get() <= 7

        cleanup:
        builder.close()
        pool.shutdownNow()
    }

    def 'PARTIAL strategy waits for all items and returns successful items when some fail'() {
        given:
        def failing = [1L, 4L] as Set
        def slowParams = [0L, 1L, 2L, 3L, 4L] as LinkedHashSet
        def batch = new BatchCommand<Ctx, Long, String>() {
            Set<Long> batchParam(Ctx context) { slowParams }
            BatchStrategy batchStrategy() { BatchStrategy.PARTIAL }
            String run(Ctx context, Long item) {
                Thread.sleep(item == 3L ? 120 : 15)
                if (failing.contains(item)) throw new RuntimeException('boom ' + item)
                "v${item}"
            }
        }

        when:
        def runner = new JobBuilder<Ctx>().node('batch', batch).maxConcurrency(3).run(new Ctx())

        then:
        runner.getResult('batch') == [0L: 'v0', 2L: 'v2', 3L: 'v3']
        !BatchStrategy.PARTIAL.isAll()
        BatchStrategy.PARTIAL.isPartial()
    }

    def 'PARTIAL strategy with all items failing fails the DAG or runs node fallback'() {
        given:
        def allFail = new TrackingBatch([0L, 1L, 2L] as Set, BatchStrategy.PARTIAL, Set.of(0L, 1L, 2L), 5)

        when:
        new JobBuilder<Ctx>().node('batch', allFail).run(new Ctx())

        then:
        thrown(ExecutionException)

        when:
        def withFallback = new AsyncFallbackPartialBatch()
        def runner = new JobBuilder<Ctx>().node('batch', withFallback).run(new Ctx())

        then:
        runner.getResult('batch') == [99L: 'fallback-batch']
    }

    static class AsyncFallbackPartialBatch implements BatchCommand<Ctx, Long, String> {
        Set<Long> batchParam(Ctx context) { [0L, 1L] as Set }
        BatchStrategy batchStrategy() { BatchStrategy.PARTIAL }
        String run(Ctx context, Long item) { throw new RuntimeException('nope') }
        boolean hasFallback() { true }
        Map<Long, String> fallback(Ctx context, Throwable cause) { [99L: 'fallback-batch'] }
    }

    def 'PARTIAL with empty params returns empty map'() {
        given:
        def batch = new TrackingBatch(Set.of(), BatchStrategy.PARTIAL)

        when:
        def runner = new JobBuilder<Ctx>().node('batch', batch).run(new Ctx())

        then:
        runner.getResult('batch') == [:]
    }

    def 'ANY with maxConcurrency never starts whole batch and respects in-flight cap'() {
        given:
        def latch = new CountDownLatch(1)
        def batch = new TrackingBatch(range(100), BatchStrategy.ANY, Set.of(), 0, latch)

        when:
        def builder = new JobBuilder<Ctx>()
        builder.node('batch', batch).maxConcurrency(5)
        def runner = builder.run(new Ctx())

        then:
        runner.getResult('batch').size() >= 1
        batch.maxInFlight.get() <= 5
        batch.started.get() <= 5

        cleanup:
        latch.countDown()
        builder.close()
    }

    def 'timeout and cancellation with maxConcurrency stop dispatching queued items'() {
        given:
        def batch = new TrackingBatch(range(500), BatchStrategy.ALL, Set.of(), 2000)

        when:
        def builder = new JobBuilder<Ctx>().useVirtualThreads()
        builder.node('batch', batch).maxConcurrency(10).timeout(Duration.ofMillis(100))
        builder.run(new Ctx())

        then:
        thrown(ExecutionException)
        batch.started.get() <= 10

        cleanup:
        builder.close()
    }

    def 'huge synchronous batch with small maxConcurrency does not overflow stack'() {
        given:
        def direct = { Runnable r -> r.run() } as Executor
        def batch = new TrackingBatch(range(3000), BatchStrategy.ALL, Set.of(), 0, null, direct)

        when:
        def builder = new JobBuilder<Ctx>()
        builder.node('batch', batch).maxConcurrency(3)
        def runner = builder.run(new Ctx())

        then:
        runner.getResult('batch').size() == 3000

        cleanup:
        builder.close()
    }

    def 'maxConcurrency is snapshotted per run and shared builders do not leak state'() {
        given:
        def batch = new TrackingBatch(range(40), BatchStrategy.ALL, Set.of(), 10)
        def builder = new JobBuilder<Ctx>().useVirtualThreads()
        builder.node('batch', batch).maxConcurrency(4)

        when:
        def results = (0..<4).collect {
            def r = builder.run(new Ctx())
            r.getResult('batch').size()
        }

        then:
        results == [40, 40, 40, 40]
        batch.maxInFlight.get() <= 4

        cleanup:
        builder.close()
    }

    def 'batch item slots remain occupied across delayed retries'() {
        given:
        def outstanding = new AtomicInteger()
        def peak = new AtomicInteger()
        def attempts = new java.util.concurrent.ConcurrentHashMap<Integer, AtomicInteger>()
        def batch = new BatchCommand<Ctx, Integer, String>() {
            Set<Integer> batchParam(Ctx c) { (1..20) as LinkedHashSet }
            String run(Ctx c, Integer item) {
                int attempt = attempts.computeIfAbsent(item) { new AtomicInteger() }.incrementAndGet()
                if (attempt == 1) {
                    peak.accumulateAndGet(outstanding.incrementAndGet(), Math::max)
                    throw new IllegalStateException('retry')
                }
                outstanding.decrementAndGet()
                'ok'
            }
        }
        def builder = new JobBuilder<Ctx>().useVirtualThreads().node('batch', batch)
                .maxConcurrency(2).retry(1, Duration.ofMillis(10))

        expect:
        builder.run(new Ctx()).getResult('batch').size() == 20
        peak.get() <= 2
        outstanding.get() == 0

        cleanup:
        builder.close()
    }

    def 'invalid maxConcurrency arguments are rejected'() {
        when:
        new JobBuilder<Ctx>().maxConcurrency(5)
        then:
        thrown(DagFlowBuildException)

        when:
        new JobBuilder<Ctx>().node('b', new TrackingBatch(range(2), BatchStrategy.ALL)).maxConcurrency(0)
        then:
        thrown(IllegalArgumentException)
    }
}
