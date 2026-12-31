package com.lesofn.dagflow.examples;

import com.lesofn.dagflow.JobBuilder;
import com.lesofn.dagflow.api.AsyncCommand;
import com.lesofn.dagflow.api.BatchCommand;
import com.lesofn.dagflow.api.BatchStrategy;
import com.lesofn.dagflow.api.context.DagFlowContext;
import com.lesofn.dagflow.context.ContextPropagator;
import com.lesofn.dagflow.listener.DagFlowEvent;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

/**
 * Demonstrates the five P0 capabilities together on an AI-style orchestration:
 * multi-source recall with throttling and partial results, primary/backup model call with
 * per-attempt timeout and retry, optional profile enrichment, context propagation and a
 * listener-backed degradation/retry summary built on DagFlowListener.
 */
public final class RoadmapP0Example {
    private RoadmapP0Example() {}

    public static final class Request extends DagFlowContext {}

    private static final ThreadLocal<String> REQUEST_ID = new ThreadLocal<>();

    public static void main(String[] args) throws Exception {
        REQUEST_ID.set("req-p0-42");
        AtomicInteger retries = new AtomicInteger();
        AtomicInteger degradations = new AtomicInteger();
        AtomicInteger fallbacks = new AtomicInteger();
        List<DagFlowEvent> events = java.util.Collections.synchronizedList(new ArrayList<>());
        CountDownLatch neverRelease = new CountDownLatch(1);

        try {
            BatchCommand<Request, Integer, String> recall = new BatchCommand<>() {
                @Override public Set<Integer> batchParam(Request request) {
                    return Set.of(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23, 24);
                }
                @Override public BatchStrategy batchStrategy() { return BatchStrategy.PARTIAL; }
                @Override public String run(Request request, Integer item) throws Exception {
                    Thread.sleep(5);
                    if (item % 6 == 0) throw new IllegalStateException("shard " + item + " unavailable");
                    return "doc-" + item + "-" + REQUEST_ID.get();
                }
            };

            AsyncCommand<Request, String> primaryModel = new AsyncCommand<>() {
                private final AtomicInteger attempts = new AtomicInteger();
                @Override public String run(Request request) throws Exception {
                    if (attempts.incrementAndGet() == 1) {
                        neverRelease.await();
                        return "unexpected";
                    }
                    return "primary-answer(request=" + REQUEST_ID.get() + ")";
                }
            };

            try (JobBuilder<Request> builder = new JobBuilder<Request>()
                    .useVirtualThreads()
                    .enableReplay()
                    .contextPropagator(ContextPropagator.combine(
                            ContextPropagator.of(REQUEST_ID), ContextPropagator.mdc()))
                    .listener(event -> {
                        events.add(event);
                        if (event.getType() == DagFlowEvent.Type.RETRY) retries.incrementAndGet();
                        if (event.getType() == DagFlowEvent.Type.FALLBACK) fallbacks.incrementAndGet();
                        if (event.getType() == DagFlowEvent.Type.END && event.isDegraded()) degradations.incrementAndGet();
                    })) {
                builder.node("recall", recall).maxConcurrency(6)
                        .node("profile", (Function<Request, String>) r -> {
                            throw new IllegalStateException("profile service down");
                        })
                        .node("generate", primaryModel)
                        .attemptTimeout(Duration.ofMillis(100)).retry(2, Duration.ofMillis(20))
                        .depend("recall")
                        .node("rank", (Function<Request, String>) r -> {
                            Object profile = r.getResult("profile");
                            return "ranked(" + profile + ") for " + REQUEST_ID.get();
                        })
                        .dependOptional("profile");

                var runner = builder.run(new Request());
                @SuppressWarnings("unchecked")
                Map<Integer, String> recallResult = runner.getResult("recall");
                String answer = runner.getResult("generate");
                String ranked = runner.getResult("rank");

                if (recallResult.size() != 20) {
                    throw new IllegalStateException("Expected 20 partial recall results, got " + recallResult.size());
                }
                if (!"primary-answer(request=req-p0-42)".equals(answer)) {
                    throw new IllegalStateException("Expected primary model to succeed on retry, got " + answer);
                }
                if (!"ranked(null) for req-p0-42".equals(ranked)) {
                    throw new IllegalStateException("Expected optional profile failure to yield null, got " + ranked);
                }
                if (retries.get() < 1) {
                    throw new IllegalStateException("Expected retry events from listener");
                }
                runner.getReplayRecord();
                System.out.println("[P0] recall partial items = " + recallResult.size() + "/24 (maxConcurrency=6)");
                System.out.println("[P0] model answer = " + answer);
                System.out.println("[P0] optional-dependency rank result = " + ranked);
                System.out.println("[P0] listener summary: retries=" + retries.get()
                        + ", fallbacks=" + fallbacks.get() + ", degradedEnd=" + degradations.get());
                System.out.println(runner.getReplayRecord().toGantt());
            }
        } finally {
            neverRelease.countDown();
            REQUEST_ID.remove();
        }
    }
}
