package com.lesofn.dagflow

import com.lesofn.dagflow.api.*
import com.lesofn.dagflow.api.context.DagFlowContext
import com.lesofn.dagflow.context.ContextPropagator
import com.lesofn.dagflow.executor.DagFlowExecutor
import com.lesofn.dagflow.executor.DagFlowExecutorConfig
import com.lesofn.dagflow.listener.DagFlowEvent
import com.lesofn.dagflow.model.NodeState
import spock.lang.Specification
import spock.lang.Tag
import spock.lang.Timeout
import java.time.Duration
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Function

@Tag('stress')
@Timeout(240)
class RoadmapRaceStressSpec extends Specification {
    static class Ctx extends DagFlowContext {}
    static final ThreadLocal<String> REQUEST = new ThreadLocal<>()

    def 'seeded combinations preserve completion fallback cancellation and caller context invariants'() {
        given:
        int iterations = Integer.getInteger('dagflow.stress.iterations', 2000)
        long seed = Long.getLong('dagflow.stress.seed', 20261231L)
        def workers = Executors.newFixedThreadPool(4)
        def requests = new AtomicInteger()

        when:
        def futures = (0..<4).collect { worker ->
            workers.submit({ ->
                def random = new Random(seed + worker)
                for (int iteration = worker; iteration < iterations; iteration += 4) {
                    String request = 'seed-' + seed + '-run-' + iteration
                    REQUEST.set(request)
                    def events = new ConcurrentLinkedQueue<DagFlowEvent>()
                    def client = new ArrayList<CompletableFuture<String>>()
                    def owned = new ArrayList<ExecutorService>()
                    def context = new Ctx()
                    int mode = random.nextInt(4)
                    DagFlowExecutor shared
                    if (mode == 0) shared = DagFlowExecutor.defaultExecutor()
                    else if (mode == 1) shared = DagFlowExecutor.virtualThreads()
                    else {
                        ExecutorService pool = mode == 2 ? Executors.newFixedThreadPool(2) :
                                new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<Runnable>(2),
                                        new ThreadPoolExecutor.CallerRunsPolicy())
                        owned.add(pool)
                        shared = DagFlowExecutor.custom(new DagFlowExecutorConfig().asyncExecutor(pool).calcExecutor(pool))
                    }
                    boolean cancel = random.nextInt(6) == 0
                    boolean close = !cancel && random.nextInt(10) == 0
                    def builder = new JobBuilder<Ctx>().executor(shared).enableReplay()
                            .contextPropagator(ContextPropagator.of(REQUEST)).failFast(random.nextBoolean())
                            .dagTimeout(Duration.ofSeconds(2))
                    int count = 2 + random.nextInt(6)
                    builder.listener({ DagFlowEvent event ->
                        events.add(event)
                        if (event.type == DagFlowEvent.Type.START && event.nodeName == 'n0') {
                            if (cancel) context.cancel()
                            if (close) Thread.startVirtualThread { shared.close(0, TimeUnit.SECONDS) }
                        }
                    })
                    for (int n = 0; n < count; n++) {
                        int behavior = random.nextInt(4)
                        String name = 'n' + n
                        if (behavior == 0) {
                            def stage = new CompletableFuture<String>()
                            client.add(stage)
                            def command = new CompletionStageCommand<Ctx, String>() {
                                CompletionStage<String> runAsync(Ctx c) {
                                    if (REQUEST.get() != request) throw new AssertionError('stage context')
                                    stage
                                }
                                boolean hasFallback() { true }
                                String fallback(Ctx c, Throwable cause) { 'backup:' + REQUEST.get() }
                            }
                            builder.node(name, command).attemptTimeout(Duration.ofMillis(4)).retry(1, Duration.ofMillis(1))
                        } else if (behavior == 1) {
                            def command = new AsyncCommand<Ctx, String>() {
                                String run(Ctx c) {
                                    if (REQUEST.get() != request) throw new AssertionError('attempt context')
                                    throw new IllegalStateException('expected failure')
                                }
                                boolean hasFallback() { true }
                                String fallback(Ctx c, Throwable failure) { 'backup:' + REQUEST.get() }
                            }
                            builder.node(name, command).retry(1, RetryBackoff.exponential(Duration.ofMillis(1), Duration.ofMillis(2), 0.3d))
                        } else if (behavior == 2) {
                            BatchStrategy selectedStrategy = [BatchStrategy.ALL, BatchStrategy.PARTIAL, BatchStrategy.ANY, BatchStrategy.atLeast(2)][random.nextInt(4)]
                            def batch = new BatchCommand<Ctx, Integer, String>() {
                                Set<Integer> batchParam(Ctx c) { [1, 2, 3] as LinkedHashSet }
                                BatchStrategy batchStrategy() { selectedStrategy }
                                String run(Ctx c, Integer item) {
                                    if (REQUEST.get() != request) throw new AssertionError('batch context')
                                    if (item == 1) throw new IllegalArgumentException('partial')
                                    request
                                }
                                boolean hasFallback() { true }
                                Map<Integer, String> fallback(Ctx c, Throwable failure) { [9: request] }
                            }
                            builder.node(name, batch).maxConcurrency(1 + random.nextInt(2))
                        } else {
                            builder.node(name, { Ctx c ->
                                if (REQUEST.get() != request) throw new AssertionError('function context')
                                request
                            } as Function)
                        }
                        if (n > 0 && random.nextBoolean()) {
                            String dependency = 'n' + random.nextInt(n)
                            if (random.nextBoolean()) builder.depend(dependency)
                            else builder.dependOptional(dependency)
                        }
                        if (random.nextInt(5) == 0) builder.timeout(Duration.ofMillis(8))
                    }
                    Throwable failure = null
                    try {
                        builder.run(context)
                    } catch (ExecutionException error) { failure = error.cause }
                    finally {
                        builder.close()
                        shared.close(0, TimeUnit.SECONDS)
                        owned.forEach { it.shutdownNow() }
                        client.forEach { it.cancel(true) }
                    }
                    if (!cancel && !close && failure != null) {
                        // Node-level timeout is configured on some functions without fallback.
                        if (!(failure instanceof TimeoutException) && !(failure instanceof CancellationException)) {
                            throw new AssertionError(request + ' mode=' + mode + ' unexpected failure', failure)
                        }
                    }
                    if (context.replayRecord == null || context.replayRecord.nodeRecords.size() != count) {
                        throw new AssertionError(request + ' incomplete replay')
                    }
                    for (int n = 0; n < count; n++) {
                        def observed = events.findAll { it.nodeName == 'n' + n }
                        if (observed.count { it.type == DagFlowEvent.Type.END } != 1 ||
                                observed.count { it.type == DagFlowEvent.Type.FALLBACK } > 1) {
                            throw new AssertionError(request + ' duplicate/missing events for n' + n)
                        }
                        if (observed.last().type != DagFlowEvent.Type.END) {
                            throw new AssertionError(request + ' event after END for n' + n)
                        }
                    }
                    if (context.replayRecord.nodeRecords.any { it.state in [NodeState.RUNNING, NodeState.WAITING] }) {
                        throw new AssertionError(request + ' nonterminal replay')
                    }
                    if (Thread.interrupted() || REQUEST.get() != request) throw new AssertionError(request + ' caller context/interrupt leak')
                    REQUEST.remove()
                    requests.incrementAndGet()
                }
                true
            } as Callable)
        }
        futures.each { assert it.get(220, TimeUnit.SECONDS) }

        then:
        requests.get() == iterations

        cleanup:
        workers.shutdownNow()
        REQUEST.remove()
    }
}
