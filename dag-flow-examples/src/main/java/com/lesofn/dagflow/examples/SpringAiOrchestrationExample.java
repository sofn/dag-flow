package com.lesofn.dagflow.examples;

import com.lesofn.dagflow.JobBuilder;
import com.lesofn.dagflow.api.CompletionStageCommand;
import com.lesofn.dagflow.api.NodeRef;
import com.lesofn.dagflow.api.RetryBackoff;
import com.lesofn.dagflow.api.context.DagFlowContext;
import org.springframework.ai.chat.model.StreamingChatModel;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import java.time.Duration;
import java.util.concurrent.CompletionStage;
import java.util.stream.Collectors;

/** Real Spring AI streaming calls composed with retrieval and cancellable primary/backup execution. */
public final class SpringAiOrchestrationExample {
    public static final NodeRef<String> DOCUMENTS = NodeRef.of("documents", String.class);
    public static final NodeRef<String> ANSWER = NodeRef.of("answer", String.class);

    public static final class Request extends DagFlowContext {
        private final String question;
        public Request(String question) { this.question = question; }
    }

    private SpringAiOrchestrationExample() {}

    public static JobBuilder<Request> graph(StreamingChatModel primary, StreamingChatModel backup,
                                             Duration attemptTimeout, int retries) {
        JobBuilder<Request> builder = new JobBuilder<Request>().useVirtualThreads().enableReplay()
                .dagTimeout(Duration.ofSeconds(15));
        builder.node("vector", (java.util.function.Function<Request, String>) r -> "Vector retrieval: DAG dependencies allow independent calls to overlap.")
                .node("keyword", (java.util.function.Function<Request, String>) r -> "Keyword retrieval: timeouts and cancellation require client cooperation.")
                .node(DOCUMENTS, (java.util.function.Function<Request, String>) r -> r.getResult("vector") + "\n" + r.getResult("keyword"))
                .depend("vector", "keyword")
                .node(ANSWER, new CompletionStageCommand<Request, String>() {
                    private String prompt(Request request) {
                        return "Use these documents to answer: " + request.question + "\n" + request.getResult(DOCUMENTS);
                    }
                    @Override public CompletionStage<String> runAsync(Request request) {
                        return primary.stream(prompt(request)).collect(Collectors.joining()).toFuture();
                    }
                    @Override public boolean hasFallback() { return true; }
                    @Override public String fallback(Request request, Throwable cause) {
                        return backup.stream(prompt(request)).collect(Collectors.joining()).block(Duration.ofSeconds(5));
                    }
                }).depend(DOCUMENTS).attemptTimeout(attemptTimeout)
                .retry(retries, RetryBackoff.exponential(Duration.ofMillis(100), Duration.ofMillis(500), 0.2));
        return builder;
    }

    public static ModelHandle model(String baseUrl, String apiKey, String model) {
        return model(baseUrl, apiKey, model, builder -> {});
    }

    public static ModelHandle model(String baseUrl, String apiKey, String model,
            org.springframework.ai.openai.http.okhttp.OpenAiHttpClientBuilderCustomizer customizer) {
        java.util.List<java.util.concurrent.ExecutorService> dispatchers = new java.util.ArrayList<>();
        OpenAiChatModel chat = OpenAiChatModel.builder().options(OpenAiChatOptions.builder().baseUrl(baseUrl).apiKey(apiKey)
                .model(model).timeout(Duration.ofSeconds(8)).maxRetries(0).build())
                .httpClientBuilderCustomizer(builder -> {
                    var dispatcher = java.util.concurrent.Executors.newCachedThreadPool();
                    dispatchers.add(dispatcher);
                    builder.dispatcherExecutorService(dispatcher).maxIdleConnections(0).keepAliveDuration(Duration.ofSeconds(30));
                    customizer.customize(builder);
                }).build();
        return new ModelHandle(chat, dispatchers);
    }

    /** Explicit client resource ownership for this standalone demonstration. */
    public record ModelHandle(OpenAiChatModel model, java.util.List<java.util.concurrent.ExecutorService> dispatchers) implements AutoCloseable {
        @Override public void close() {
            dispatchers.forEach(java.util.concurrent.ExecutorService::shutdownNow);
        }
    }

    public static void main(String[] args) throws Exception {
        String endpoint = required("DAGFLOW_AI_BASE_URL");
        String key = required("DAGFLOW_AI_API_KEY");
        String question = args.length == 0 ? "How does request-level DAG orchestration help remote calls?" : String.join(" ", args);
        try (ModelHandle primary = model(endpoint, key, required("DAGFLOW_AI_PRIMARY_MODEL"));
             ModelHandle backup = model(endpoint, key, required("DAGFLOW_AI_BACKUP_MODEL"));
             JobBuilder<Request> builder = graph(primary.model(), backup.model(), Duration.ofSeconds(3), 1)) {
            var runner = builder.run(new Request(question));
            System.out.println(runner.getResult(ANSWER));
            System.out.println(runner.getReplayRecord().toGantt());
        }
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Set " + name);
        return value;
    }
}
