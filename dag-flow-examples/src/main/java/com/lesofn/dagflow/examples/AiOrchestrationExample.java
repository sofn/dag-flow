package com.lesofn.dagflow.examples;

import com.lesofn.dagflow.JobBuilder;
import com.lesofn.dagflow.api.AsyncCommand;
import com.lesofn.dagflow.api.context.DagFlowContext;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/** Fake model clients demonstrate retrieval and cooperative timeout cancellation. */
public final class AiOrchestrationExample {
    private AiOrchestrationExample() {}

    public static final class Request extends DagFlowContext {}

    public static void main(String[] args) throws Exception {
        CountDownLatch interrupted = new CountDownLatch(1);
        AsyncCommand<Request, String> primary = new AsyncCommand<>() {
            @Override public String run(Request request) throws Exception {
                try {
                    Thread.sleep(5000);
                    return "primary";
                } catch (InterruptedException failure) {
                    interrupted.countDown();
                    throw failure;
                }
            }
            @Override public boolean hasFallback() { return true; }
            @Override public String fallback(Request request, Throwable failure) {
                return "backup: " + request.getResult("merge");
            }
        };
        try (JobBuilder<Request> builder = new JobBuilder<Request>().useVirtualThreads().enableReplay()) {
            var runner = builder
                    .node("vector", (Function<Request, String>) request -> "vector documents")
                    .node("keyword", (Function<Request, String>) request -> "keyword documents")
                    .node("merge", (Function<Request, String>) request -> request.getResult("vector") + ", " + request.getResult("keyword"))
                    .depend("vector", "keyword")
                    .node("generate", primary).depend("merge").timeout(Duration.ofMillis(100))
                    .run(new Request());
            String answer = runner.getResult("generate");
            if (!answer.startsWith("backup:") || !interrupted.await(2, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Expected fallback and interrupted primary client");
            }
            System.out.println(answer);
        }
    }
}
