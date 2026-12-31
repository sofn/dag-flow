package com.lesofn.dagflow.examples;

import com.lesofn.dagflow.model.NodeState;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

class SpringAiOrchestrationExampleTest {
    @Test
    void realSpringAiStreamingClientCancelsTimedOutHttpRequestAndUsesBackup() throws Exception {
        HttpServer server = HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        var workers = Executors.newCachedThreadPool();
        server.setExecutor(workers);
        CountDownLatch requested = new CountDownLatch(1);
        CountDownLatch disconnected = new CountDownLatch(1);
        server.createContext("/v1/chat/completions", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            boolean primary = body.contains("primary-model");
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, 0);
            try (var output = exchange.getResponseBody()) {
                if (primary) requested.countDown();
                for (int i = 0; primary || i < 1; i++) {
                    String chunk = "data: {\"id\":\"local\",\"object\":\"chat.completion.chunk\",\"created\":1,"
                            + "\"model\":\"local\",\"choices\":[{\"index\":0,\"delta\":{\"content\":\""
                            + (primary ? "waiting " : "backup answer") + "\"},\"finish_reason\":null}]}\n\n";
                    output.write(chunk.getBytes(StandardCharsets.UTF_8));
                    output.flush();
                    if (primary) Thread.sleep(20);
                }
                output.write("data: [DONE]\n\n".getBytes(StandardCharsets.UTF_8));
            } catch (IOException cancelled) {
                if (primary) disconnected.countDown();
            } catch (InterruptedException shutdown) {
                Thread.currentThread().interrupt();
            } finally { exchange.close(); }
        });
        server.start();
        String endpoint = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
        try (var primary = SpringAiOrchestrationExample.model(endpoint, "local-test", "primary-model");
             var backup = SpringAiOrchestrationExample.model(endpoint, "local-test", "backup-model");
             var graph = SpringAiOrchestrationExample.graph(primary.model(), backup.model(), Duration.ofSeconds(3), 0)) {
            var result = graph.run(new SpringAiOrchestrationExample.Request("What do the retrieved documents say?"));
            assertEquals("backup answer", result.getResult(SpringAiOrchestrationExample.ANSWER));
            assertTrue(requested.await(1, TimeUnit.SECONDS), "Primary HTTP stream must have started");
            assertTrue(disconnected.await(3, TimeUnit.SECONDS), "Timeout must cancel the HTTP subscription");
            var record = result.getReplayRecord().getNodeRecords().stream()
                    .filter(node -> node.getNodeName().equals("answer")).findFirst().orElseThrow();
            assertTrue(record.isDegraded());
            assertEquals(NodeState.SUCCESS, record.getState());
        } finally {
            server.stop(0);
            workers.shutdownNow();
        }
    }
}
