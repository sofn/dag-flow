package com.lesofn.dagflow.examples;

import com.lesofn.dagflow.JobBuilder;
import com.lesofn.dagflow.JobRunner;
import com.lesofn.dagflow.api.AsyncCommand;
import com.lesofn.dagflow.api.context.DagFlowContext;
import com.lesofn.dagflow.replay.DagFlowReplay;

import java.io.*;

/**
 * 序列化示例：运行一次 DAG 并启用 replay，将 {@link DagFlowReplay} 序列化/反序列化后重新打印。
 */
public class SerializationExample {

    public static class RequestContext extends DagFlowContext {
        private final String requestId;

        public RequestContext(String requestId) {
            this.requestId = requestId;
        }
    }

    public static class FetchNameCommand implements AsyncCommand<RequestContext, String> {
        @Override
        public String run(RequestContext context) throws Exception {
            Thread.sleep(20);
            return "user-" + context.requestId;
        }
    }

    public static class GreetingCommand implements AsyncCommand<RequestContext, String> {
        @Override
        public String run(RequestContext context) throws Exception {
            String name = context.getResult(FetchNameCommand.class);
            Thread.sleep(10);
            return "Hello, " + name;
        }
    }

    public static void main(String[] args) throws Exception {
        long start = System.currentTimeMillis();
        DagFlowReplay replay;
        try (JobBuilder<RequestContext> builder = new JobBuilder<RequestContext>()) {
            JobRunner<RequestContext> runner = builder
                    .node(FetchNameCommand.class)
                    .node(GreetingCommand.class).depend(FetchNameCommand.class)
                    .enableReplay()
                    .run(new RequestContext("A-123"));

            String greeting = runner.getResult(GreetingCommand.class);
            System.out.println("[Serialization] " + greeting);
            replay = runner.getReplayRecord();
        }

        // Serialize and deserialize the replay record
        byte[] bytes = serialize(replay);
        System.out.println("[Serialization] replay serialized size: " + bytes.length + " bytes");
        DagFlowReplay restored = deserialize(bytes);

        System.out.println("[Serialization] restored id: " + restored.getId());
        System.out.println("[Serialization] restored node count: " + restored.getNodeCount());
        System.out.println("[Serialization] restored text timeline:\n" + restored.toTimeline());
        System.out.println("[Serialization] elapsed " + (System.currentTimeMillis() - start) + "ms");
    }

    private static byte[] serialize(Object object) throws IOException {
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream();
             ObjectOutputStream oos = new ObjectOutputStream(baos)) {
            oos.writeObject(object);
            return baos.toByteArray();
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> T deserialize(byte[] bytes) throws IOException, ClassNotFoundException {
        try (ByteArrayInputStream bais = new ByteArrayInputStream(bytes);
             ObjectInputStream ois = new ObjectInputStream(bais)) {
            return (T) ois.readObject();
        }
    }
}
