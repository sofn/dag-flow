package com.lesofn.dagflow

import com.lesofn.dagflow.api.AsyncCommand
import com.lesofn.dagflow.api.context.DagFlowContext
import com.lesofn.dagflow.error.ErrorDecision
import com.lesofn.dagflow.listener.DagFlowEvent
import com.lesofn.dagflow.listener.DagFlowListener
import com.lesofn.dagflow.model.NodeState
import com.lesofn.dagflow.tracing.DagFlowTracing
import io.opentelemetry.api.trace.StatusCode
import io.opentelemetry.sdk.OpenTelemetrySdk
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter
import io.opentelemetry.sdk.trace.SdkTracerProvider
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor
import spock.lang.Specification
import spock.lang.Timeout

import java.time.Duration
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Function

@Timeout(20)
class ObservabilitySpec extends Specification {

    static class Ctx extends DagFlowContext {}

    static class RetryFallbackJob implements AsyncCommand<Ctx, String> {
        final AtomicInteger attempts = new AtomicInteger()
        String run(Ctx context) { throw new RuntimeException("fail-" + attempts.incrementAndGet()) }
        boolean hasFallback() { true }
        String fallback(Ctx context, Throwable cause) { 'fallback-value' }
    }

    private static List<DagFlowEvent> eventsOf(Collection<DagFlowEvent> events, String node) {
        return new ArrayList<>(events.findAll { it.nodeName == node })
    }

    def 'retry then fallback emits START RETRY FALLBACK END and records replay fields'() {
        given:
        Collection<DagFlowEvent> events = new ConcurrentLinkedQueue<DagFlowEvent>()

        when:
        def runner = new JobBuilder<Ctx>().enableReplay().listener({ e -> events.add(e) } as DagFlowListener)
                .node('recall', new RetryFallbackJob()).retry(2, Duration.ofMillis(10))
                .run(new Ctx())

        then:
        runner.getResult('recall') == 'fallback-value'
        def ne = eventsOf(events, 'recall')
        ne*.type == [DagFlowEvent.Type.START, DagFlowEvent.Type.RETRY, DagFlowEvent.Type.RETRY,
                     DagFlowEvent.Type.FALLBACK, DagFlowEvent.Type.END]

        and: 'retry events carry upcoming attempt and failure cause'
        ne[1].attempt == 2 && ne[1].retryCount == 1 && ne[1].error.message == 'fail-1'
        ne[2].attempt == 3 && ne[2].retryCount == 2 && ne[2].error.message == 'fail-2'

        and: 'fallback event carries cause and attempts so far'
        ne[3].error.message == 'fail-3' && ne[3].attempt == 3 && ne[3].degraded

        and: 'END event is marked degraded with counts'
        def end = ne[4]
        end.state == NodeState.SUCCESS && end.degraded && end.attempt == 3 && end.retryCount == 2

        and: 'replay shows degradation and retry counts instead of plain SUCCESS'
        def record = runner.replayRecord.nodeRecords.find { it.nodeName == 'recall' }
        record.degraded
        record.retryCount == 2
        record.attemptCount == 3
        record.state == NodeState.SUCCESS
        runner.replayRecord.toGantt().contains('DEGRADED')

    }

    def 'degradation and retry fields survive Java serialization'() {
        given:
        def runner = new JobBuilder<Ctx>().enableReplay()
                .node('degradedSer', new RetryFallbackJob()).retry(2, Duration.ofMillis(5))
                .run(new Ctx())

        when:
        def record = runner.replayRecord.nodeRecords[0]
        def bytes = new ByteArrayOutputStream()
        def oos = new ObjectOutputStream(bytes)
        oos.writeObject(record)
        oos.close()
        def restored = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))
                .readObject() as com.lesofn.dagflow.replay.NodeReplayRecord

        then:
        restored.degraded
        restored.retryCount == 2
        restored.attemptCount == 3
        restored.state == NodeState.SUCCESS
    }

    def 'retry then success emits RETRY without FALLBACK and records degraded=false'() {
        given:
        def attempts = new AtomicInteger()
        Collection<DagFlowEvent> events = new ConcurrentLinkedQueue<DagFlowEvent>()

        when:
        def runner = new JobBuilder<Ctx>().enableReplay().listener({ e -> events.add(e) } as DagFlowListener)
                .node('recover', { Ctx c -> if (attempts.incrementAndGet() <= 2) throw new IllegalStateException('boom'); 'recovered' } as Function)
                .retry(3, Duration.ofMillis(5))
                .run(new Ctx())

        then:
        runner.getResult('recover') == 'recovered'
        def ne = eventsOf(events, 'recover')
        ne.count { it.type == DagFlowEvent.Type.START } == 1
        ne.count { it.type == DagFlowEvent.Type.RETRY } == 2
        ne.count { it.type == DagFlowEvent.Type.FALLBACK } == 0
        def end = ne.last()
        end.type == DagFlowEvent.Type.END && end.state == NodeState.SUCCESS && !end.degraded && end.attempt == 3 && end.retryCount == 2

        and:
        def record = runner.replayRecord.nodeRecords[0]
        !record.degraded
        record.retryCount == 2
        record.attemptCount == 3
        record.errorMessage == null
    }

    def 'timeout fallback records TIMEOUT state plus degraded flag and tracing event'() {
        given:
        def exporter = InMemorySpanExporter.create()
        def otel = OpenTelemetrySdk.builder().setTracerProvider(SdkTracerProvider.builder()
                .addSpanProcessor(SimpleSpanProcessor.create(exporter)).build()).build()
        DagFlowTracing.setOpenTelemetry(otel)
        Collection<DagFlowEvent> events = new ConcurrentLinkedQueue<DagFlowEvent>()
        def slow = new AsyncCommand<Ctx, String>() {
            String run(Ctx context) { Thread.sleep(5000); 'slow' }
            boolean hasFallback() { true }
            String fallback(Ctx context, Throwable cause) { 'timeout-backup' }
        }

        when:
        def runner = new JobBuilder<Ctx>().useVirtualThreads().enableReplay().listener({ e -> events.add(e) } as DagFlowListener)
                .node('model', slow).timeout(Duration.ofMillis(80))
                .run(new Ctx())

        then:
        runner.getResult('model') == 'timeout-backup'
        def fb = eventsOf(events, 'model').find { it.type == DagFlowEvent.Type.FALLBACK }
        fb != null && fb.error instanceof TimeoutException
        def end = eventsOf(events, 'model').last()
        end.type == DagFlowEvent.Type.END && end.state == NodeState.TIMEOUT && end.degraded

        and:
        def record = runner.replayRecord.nodeRecords[0]
        record.state == NodeState.TIMEOUT
        record.degraded
        runner.replayRecord.toGantt().contains('DEGRADED')

        and: 'node span carries degraded flag and fallback event'
        def span = exporter.finishedSpanItems.find { it.name == 'dagflow.node.model' }
        span.attributes.get(DagFlowTracing.ATTR_DEGRADED)
        span.attributes.get(DagFlowTracing.ATTR_DEGRADED) as boolean
        span.events.any { it.name == 'dagflow.fallback' }
        span.events.any { it.name == 'exception' }

        cleanup:
        DagFlowTracing.setOpenTelemetry(null)
    }

    def 'tracing records retry count, attempt count and span events for retry then fallback'() {
        given:
        def exporter = InMemorySpanExporter.create()
        def otel = OpenTelemetrySdk.builder().setTracerProvider(SdkTracerProvider.builder()
                .addSpanProcessor(SimpleSpanProcessor.create(exporter)).build()).build()
        DagFlowTracing.setOpenTelemetry(otel)

        when:
        new JobBuilder<Ctx>().node('degradedSpan', new RetryFallbackJob()).retry(2, Duration.ofMillis(5)).run(new Ctx())

        then:
        def span = exporter.finishedSpanItems.find { it.name == 'dagflow.node.degradedSpan' }
        span != null
        span.attributes.get(DagFlowTracing.ATTR_DEGRADED) == true
        span.attributes.get(DagFlowTracing.ATTR_RETRY_COUNT) == 2L
        span.attributes.get(DagFlowTracing.ATTR_ATTEMPT_COUNT) == 3L
        span.events.count { it.name == 'dagflow.retry' } == 2
        span.events.count { it.name == 'dagflow.fallback' } == 1
        span.events.any { it.name == 'exception' }
        span.status.statusCode == StatusCode.OK

        cleanup:
        DagFlowTracing.setOpenTelemetry(null)
    }

    def 'failed node without fallback emits FAILED END with error and summary tracing attributes'() {
        given:
        def exporter = InMemorySpanExporter.create()
        def otel = OpenTelemetrySdk.builder().setTracerProvider(SdkTracerProvider.builder()
                .addSpanProcessor(SimpleSpanProcessor.create(exporter)).build()).build()
        DagFlowTracing.setOpenTelemetry(otel)
        Collection<DagFlowEvent> events = new ConcurrentLinkedQueue<DagFlowEvent>()

        when:
        new JobBuilder<Ctx>().listener({ e -> events.add(e) } as DagFlowListener)
                .node('bad', { Ctx c -> throw new IllegalArgumentException('bad input') } as Function)
                .retry(1, Duration.ofMillis(5))
                .run(new Ctx())

        then:
        thrown(Exception)
        def ne = eventsOf(events, 'bad')
        ne*.type == [DagFlowEvent.Type.START, DagFlowEvent.Type.RETRY, DagFlowEvent.Type.END]
        def end = ne.last()
        end.state == NodeState.FAILED && end.error != null && !end.degraded && end.attempt == 2 && end.retryCount == 1
        def span = exporter.finishedSpanItems.find { it.name == 'dagflow.node.bad' }
        span.attributes.get(DagFlowTracing.ATTR_RETRY_COUNT) == 1L
        span.attributes.get(DagFlowTracing.ATTR_ATTEMPT_COUNT) == 2L
        span.status.statusCode == StatusCode.ERROR

        cleanup:
        DagFlowTracing.setOpenTelemetry(null)
    }

    static class RootInt implements AsyncCommand<Ctx, Integer> {
        Integer run(Ctx context) { 1 }
    }

    def 'skipped node emits END with SKIPPED state and zero attempts'() {
        given:
        Collection<DagFlowEvent> events = new ConcurrentLinkedQueue<DagFlowEvent>()
        def builder = new JobBuilder<Ctx>().enableReplay().listener({ e -> events.add(e) } as DagFlowListener)
                .node("rootInt", new RootInt())
                .node('conditional', { Ctx c -> 2 } as Function).dependIf(RootInt, { Ctx c -> false } as java.util.function.Predicate)

        when:
        def r = builder.run(new Ctx())

        then:
        r.getResult('conditional') == null
        def ne = eventsOf(events, 'conditional')
        ne.size() == 1 && ne[0].type == DagFlowEvent.Type.END && ne[0].state == NodeState.SKIPPED && ne[0].attempt == 0
        r.replayRecord.nodeRecords.find { it.nodeName == 'conditional' }.attemptCount == 0
        eventsOf(events, 'rootInt')*.type == [DagFlowEvent.Type.START, DagFlowEvent.Type.END]
    }

    def 'throwing listener cannot break DAG or block other listeners'() {
        given:
        Collection<DagFlowEvent> received = new ConcurrentLinkedQueue<DagFlowEvent>()
        DagFlowListener broken = { e -> throw new IllegalStateException('listener bug') }
        DagFlowListener good = { e -> received.add(e) }

        when:
        def runner = new JobBuilder<Ctx>().listener(broken).listener(good)
                .node('ok', { Ctx c -> 'fine' } as Function)
                .run(new Ctx())

        then:
        runner.getResult('ok') == 'fine'
        eventsOf(received, 'ok')*.type == [DagFlowEvent.Type.START, DagFlowEvent.Type.END]
    }

    def 'metrics and fallback-rate counters can be built on DagFlowListener'() {
        given:
        def started = new AtomicInteger()
        def retries = new AtomicInteger()
        def degraded = new AtomicInteger()
        def failed = new AtomicInteger()
        DagFlowListener metrics = { e ->
            switch (e.type) {
                case DagFlowEvent.Type.START -> started.incrementAndGet()
                case DagFlowEvent.Type.RETRY -> retries.incrementAndGet()
                case DagFlowEvent.Type.FALLBACK -> degraded.incrementAndGet()
                case DagFlowEvent.Type.END -> { if (e.state == NodeState.FAILED || e.state == NodeState.TIMEOUT) failed.incrementAndGet() }
            }
        }
        def failTimes = new AtomicInteger()
        def builder = new JobBuilder<Ctx>().listener(metrics).onError({ ctx, err -> ErrorDecision.IGNORE })
                .node('healthy', { Ctx c -> 'ok' } as Function)
                .node('degraded', new RetryFallbackJob()).retry(1, Duration.ofMillis(5))
                .node('hardFail', { Ctx c -> throw new RuntimeException('unhandled') } as Function)

        when:
        builder.run(new Ctx())

        then:
        started.get() == 3
        retries.get() == 1
        degraded.get() == 1
        failed.get() == 1

        cleanup:
        builder.close()
    }

    def 'listener cancellation during START preserves order for every listener'() {
        given:
        def context = new Ctx()
        def observed = new ConcurrentLinkedQueue<DagFlowEvent>()
        def builder = new JobBuilder<Ctx>()
                .listener({ e -> if (e.type == DagFlowEvent.Type.START) context.cancel() })
                .listener({ e -> observed.add(e) })
                .node('work', { Ctx c -> 1 } as Function)

        when:
        builder.run(context)

        then:
        thrown(java.util.concurrent.ExecutionException)
        observed*.type == [DagFlowEvent.Type.START, DagFlowEvent.Type.END]
        observed.last().state == NodeState.CANCELLED

        cleanup:
        builder.close()
    }

    def 'external cancellation END listeners receive the captured caller context and restore the canceller'() {
        given:
        def tenant = new ThreadLocal<String>()
        tenant.set('request-tenant')
        def observed = new java.util.concurrent.atomic.AtomicReference<String>()
        def builder = new JobBuilder<Ctx>().contextPropagator(com.lesofn.dagflow.context.ContextPropagator.of(tenant))
                .listener({ e -> if (e.type == DagFlowEvent.Type.END) observed.set(tenant.get()) })
                .stageNode('remote', { Ctx c -> new java.util.concurrent.CompletableFuture<String>() } as Function)
        def entered = new java.util.concurrent.CountDownLatch(1)
        builder.listener({ e -> if (e.type == DagFlowEvent.Type.START) entered.countDown() })
        def context = new Ctx()
        def canceller = Executors.newSingleThreadExecutor()
        def cancellation = canceller.submit({ ->
            tenant.set('canceller-tenant')
            assert entered.await(3, TimeUnit.SECONDS)
            context.cancel()
            tenant.get()
        } as java.util.concurrent.Callable)

        when:
        builder.run(context)

        then:
        thrown(java.util.concurrent.ExecutionException)
        observed.get() == 'request-tenant'
        cancellation.get(3, TimeUnit.SECONDS) == 'canceller-tenant'
        tenant.get() == 'request-tenant'

        cleanup:
        tenant.remove()
        builder.close()
        canceller.shutdownNow()
    }

    def 'parallel nodes emit exactly one START and one END each without mixing node names'() {
        given:
        def queue = new ConcurrentLinkedQueue<DagFlowEvent>()
        def count = 60
        def builder = new JobBuilder<Ctx>().useVirtualThreads().listener({ e -> queue.add(e) } as DagFlowListener)
        (0..<count).each { i ->
            builder.node("n$i", { Ctx c -> Thread.sleep(5); "r$i" } as Function)
        }

        when:
        def runner = builder.run(new Ctx())

        then:
        (0..<count).every { it -> runner.getResult("n$it") == "r$it" }
        queue.count { it.type == DagFlowEvent.Type.START } == count
        queue.count { it.type == DagFlowEvent.Type.END } == count
        (0..<count).every { i ->
            def list = queue.findAll { it.nodeName == "n$i" }.toList()
            list.size() == 2 && list[0].type == DagFlowEvent.Type.START && list[1].type == DagFlowEvent.Type.END && list[1].state == NodeState.SUCCESS
        }

        cleanup:
        builder.close()
    }
}
