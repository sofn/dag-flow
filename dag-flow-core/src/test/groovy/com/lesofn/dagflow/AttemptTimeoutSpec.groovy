package com.lesofn.dagflow

import com.lesofn.dagflow.api.AsyncCommand
import com.lesofn.dagflow.api.BatchCommand
import com.lesofn.dagflow.api.context.DagFlowContext
import com.lesofn.dagflow.exception.DagFlowBuildException
import com.lesofn.dagflow.listener.DagFlowEvent
import com.lesofn.dagflow.model.NodeState
import org.slf4j.MDC
import spock.lang.Specification
import spock.lang.Timeout

import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Function

@Timeout(25)
class AttemptTimeoutSpec extends Specification {

    static class Ctx extends DagFlowContext {}

    private static Throwable rootCauseOf(Throwable t) {
        Throwable cur = t
        while (cur != null) {
            if (cur instanceof TimeoutException) return cur
            Throwable next = cur.cause
            if (next == cur) break
            cur = next
        }
        return t
    }

    def 'stuck first attempt is interrupted on attempt timeout and retry succeeds'() {
        given:
        def attempts = new AtomicInteger()
        def interrupted = new CountDownLatch(1)
        Collection<DagFlowEvent> events = new java.util.concurrent.ConcurrentLinkedQueue<>()
        def cmd = new AsyncCommand<Ctx, String>() {
            String run(Ctx context) {
                int n = attempts.incrementAndGet()
                if (n == 1) {
                    try {
                        new CountDownLatch(1).await()
                    } catch (InterruptedException e) {
                        interrupted.countDown()
                        throw e
                    }
                }
                String.valueOf(n)
            }
        }

        when:
        long start = System.currentTimeMillis()
        def builder = new JobBuilder<Ctx>().enableReplay().listener({ e -> events.add(e) })
                .node('llm', cmd).attemptTimeout(Duration.ofMillis(120)).retry(2, Duration.ofMillis(20))
        def runner = builder.run(new Ctx())
        long elapsed = System.currentTimeMillis() - start

        then:
        Integer.valueOf(runner.getResult('llm')) >= 2
        attempts.get() == Integer.valueOf(runner.getResult('llm'))
        interrupted.await(1, TimeUnit.SECONDS)
        elapsed < 4000

        and: 'observability shows retry caused by TimeoutException without degradation'
        def retryEvents = events.findAll { it.nodeName == 'llm' && it.type == DagFlowEvent.Type.RETRY }.toList()
        retryEvents.size() == Integer.valueOf(runner.getResult('llm')) - 1 && retryEvents[0].error instanceof TimeoutException
        def record = runner.replayRecord.nodeRecords[0]
        record.attemptCount == Integer.valueOf(runner.getResult('llm')) && record.retryCount == record.attemptCount - 1 && !record.degraded && record.state == NodeState.SUCCESS

        cleanup:
        builder.close()
    }

    def 'a retry can use a spare configured worker while an old attempt ignores interruption'() {
        given:
        def attempts = new AtomicInteger()
        def releaseStuck = new AtomicBoolean(false)
        def threads = Collections.synchronizedList(new ArrayList<Thread>())
        def cmd = new AsyncCommand<Ctx, String>() {
            String run(Ctx context) throws Exception {
                int n = attempts.incrementAndGet()
                threads.add(Thread.currentThread())
                if (n == 1) {
                    while (!releaseStuck.get()) {
                        try {
                            Thread.sleep(50)
                        } catch (InterruptedException ignored) {
                            // Ignores interrupt like non-interruptible I/O
                        }
                    }
                    return 'stuck-finished'
                }
                return 'fresh-thread-result'
            }
        }

        when:
        def builder = new JobBuilder<Ctx>()
                .node('call', cmd).attemptTimeout(Duration.ofMillis(60)).retry(2, Duration.ofMillis(10))
        def runner = builder.run(new Ctx())

        then:
        runner.getResult('call') == 'fresh-thread-result'
        attempts.get() >= 2
        threads.get(0) != threads.get(1)

        cleanup:
        releaseStuck.set(true)
        builder.close()
    }

    def 'all attempts timing out fails the DAG with TimeoutException cause'() {
        given:
        def attempts = new AtomicInteger()
        def cmd = new AsyncCommand<Ctx, String>() {
            String run(Ctx context) throws Exception {
                attempts.incrementAndGet()
                Thread.sleep(5000)
                'never'
            }
        }

        when:
        def builder = new JobBuilder<Ctx>()
                .node('call', cmd).attemptTimeout(Duration.ofMillis(50)).retry(1, Duration.ofMillis(10))
        builder.run(new Ctx())

        then:
        def ex = thrown(ExecutionException)
        rootCauseOf(ex) instanceof TimeoutException
        attempts.get() == 2

        cleanup:
        builder.close()
    }

    def 'all attempts timing out triggers fallback with TimeoutException cause and degraded replay'() {
        given:
        def attempts = new AtomicInteger()
        Throwable fallbackCause = null
        def cmd = new AsyncCommand<Ctx, String>() {
            String run(Ctx context) throws Exception {
                attempts.incrementAndGet()
                Thread.sleep(5000)
                'never'
            }
            boolean hasFallback() { true }
            String fallback(Ctx context, Throwable cause) {
                fallbackCause = cause
                'degraded-model-answer'
            }
        }

        when:
        def builder = new JobBuilder<Ctx>().enableReplay()
                .node('model', cmd).attemptTimeout(Duration.ofMillis(50)).retry(1, Duration.ofMillis(10))
        def runner = builder.run(new Ctx())

        then:
        runner.getResult('model') == 'degraded-model-answer'
        attempts.get() == 2
        fallbackCause instanceof TimeoutException
        fallbackCause.message.contains('Attempt')
        def record = runner.replayRecord.nodeRecords[0]
        record.degraded && record.retryCount == 1 && record.attemptCount == 2 && record.state == NodeState.SUCCESS

        cleanup:
        builder.close()
    }

    def 'command declared attemptTimeout works and builder overrides it'() {
        given:
        def cmd = new AsyncCommand<Ctx, String>() {
            int count = 0
            Duration attemptTimeout() { Duration.ofMillis(50) }
            String run(Ctx context) throws Exception {
                count++
                Thread.sleep(count == 1 ? 500 : 20)
                'done'
            }
        }

        when: 'command-level 50ms attempt timeout causes retry after first 500ms attempt times out'
        def r1 = new JobBuilder<Ctx>().node('c', cmd).retry(1, Duration.ofMillis(10)).run(new Ctx())

        then:
        r1.getResult('c') == 'done'
        cmd.count == 2

        when: 'builder overrides with generous attemptTimeout so 120ms sleep completes on attempt 1'
        def cmd2 = new AsyncCommand<Ctx, String>() {
            int count = 0
            Duration attemptTimeout() { Duration.ofMillis(20) }
            String run(Ctx context) throws Exception {
                count++
                Thread.sleep(120)
                'ok'
            }
        }
        def r2 = new JobBuilder<Ctx>().node('c', cmd2).attemptTimeout(Duration.ofSeconds(2)).run(new Ctx())

        then:
        r2.getResult('c') == 'ok'
        cmd2.count == 1

        cleanup:
        MDC.clear()
    }

    def 'node level timeout still caps total budget across attempt timeouts'() {
        given:
        def attempts = new AtomicInteger()
        def cmd = new AsyncCommand<Ctx, String>() {
            String run(Ctx context) throws Exception {
                attempts.incrementAndGet()
                Thread.sleep(5000)
                'never'
            }
        }

        when:
        def builder = new JobBuilder<Ctx>()
                .node('budget', cmd).attemptTimeout(Duration.ofMillis(60)).retry(20, Duration.ofMillis(30)).timeout(Duration.ofMillis(280))
        long start = System.currentTimeMillis()
        builder.run(new Ctx())
        long elapsed = System.currentTimeMillis() - start

        then:
        thrown(ExecutionException)
        attempts.get() < 20
        elapsed < 3000

        cleanup:
        builder.close()
    }

    def 'cancellation during an attempt stops retries promptly'() {
        given:
        def attempts = new AtomicInteger()
        def started = new CountDownLatch(1)
        def ctx = new Ctx()
        def cmd = new AsyncCommand<Ctx, String>() {
            String run(Ctx context) throws Exception {
                attempts.incrementAndGet()
                started.countDown()
                Thread.sleep(10000)
                'never'
            }
        }
        def builder = new JobBuilder<Ctx>()
                .node('cancelMe', cmd).attemptTimeout(Duration.ofSeconds(5)).retry(3, Duration.ofMillis(10))

        when:
        def pool = Executors.newSingleThreadExecutor()
        def future = pool.submit({ builder.run(ctx) } as java.util.concurrent.Callable)
        assert started.await(2, TimeUnit.SECONDS)
        ctx.cancel()
        future.get(3, TimeUnit.SECONDS)

        then:
        thrown(ExecutionException)
        attempts.get() == 1

        cleanup:
        pool.shutdownNow()
        builder.close()
    }

    def 'attemptTimeout also applies to batch items'() {
        given:
        def perItem = new java.util.concurrent.ConcurrentHashMap<Long, AtomicInteger>()
        def stuckLatch = new CountDownLatch(1)
        def batch = new BatchCommand<Ctx, Long, String>() {
            Set<Long> batchParam(Ctx context) { [1L, 2L, 3L] as LinkedHashSet }
            String run(Ctx context, Long item) throws Exception {
                int n = perItem.computeIfAbsent(item, { new AtomicInteger() }).incrementAndGet()
                if (item.longValue() == 2L && n == 1) stuckLatch.await(10, TimeUnit.SECONDS)
                return String.valueOf(item.longValue()) + ':' + String.valueOf(n)
            }
        }
        batch.run(new Ctx(), 9L) // warm Groovy method dispatch before timing sensitive run
        perItem.clear()

        when:
        def builder = new JobBuilder<Ctx>()
        builder.node('batch', batch).attemptTimeout(Duration.ofMillis(200)).retry(2, Duration.ofMillis(10))
        def runner = builder.run(new Ctx())

        then:
        runner.getResult('batch') == [1L: '1:1', 2L: '2:2', 3L: '3:1']

        cleanup:
        stuckLatch.countDown()
        builder.close()
    }

    def 'concurrent runs around timeout boundary never hang or leave nodes unrecorded'() {
        given:
        def random = new Random(42)
        def builder = new JobBuilder<Ctx>().useVirtualThreads().enableReplay()
        builder.node('boundary', { Ctx c ->
            Thread.sleep(random.nextInt(25))
            'ok'
        } as Function).attemptTimeout(Duration.ofMillis(15)).retry(3, Duration.ofMillis(5))
        def pool = Executors.newFixedThreadPool(8)

        when:
        def futures = (0..<30).collect {
            pool.submit({ ->
                try {
                    def r = builder.run(new Ctx())
                    r.replayRecord.nodeRecords.every { it.state != NodeState.RUNNING && it.state != NodeState.WAITING }
                } catch (ExecutionException expectedEitherSuccessOrTimeout) {
                    true
                }
            } as java.util.concurrent.Callable)
        }
        def outcomes = futures.collect { it.get(10, TimeUnit.SECONDS) }

        then:
        outcomes.every { it }

        cleanup:
        pool.shutdownNow()
        builder.close()
    }

    def 'invalid attemptTimeout is rejected'() {
        when:
        new JobBuilder<Ctx>().attemptTimeout(Duration.ofMillis(1))
        then:
        thrown(DagFlowBuildException)

        when:
        new JobBuilder<Ctx>().node('x', { Ctx c -> 1 } as Function).attemptTimeout(Duration.ZERO)
        then:
        thrown(IllegalArgumentException)

        when:
        new JobBuilder<Ctx>().node('x', { Ctx c -> 1 } as Function).attemptTimeout(Duration.ofMillis(-5))
        then:
        thrown(IllegalArgumentException)
    }
}
