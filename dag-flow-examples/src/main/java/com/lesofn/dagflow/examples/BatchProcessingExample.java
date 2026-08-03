package com.lesofn.dagflow.examples;

import com.lesofn.dagflow.JobBuilder;
import com.lesofn.dagflow.JobRunner;
import com.lesofn.dagflow.api.AsyncCommand;
import com.lesofn.dagflow.api.BatchCommand;
import com.lesofn.dagflow.api.BatchStrategy;
import com.lesofn.dagflow.api.context.DagFlowContext;

import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 批量处理示例
 * <p>
 * 使用 {@link BatchCommand} 并行查询一批用户ID对应的昵称，然后汇总统计。
 */
public class BatchProcessingExample {

    public static class BatchContext extends DagFlowContext {
    }

    public static class FetchUserBatchCommand implements BatchCommand<BatchContext, Long, String> {
        @Override
        public Set<Long> batchParam(BatchContext context) {
            return Set.of(1L, 2L, 3L, 4L, 5L);
        }

        @Override
        public String run(BatchContext context, Long userId) throws Exception {
            Thread.sleep(10);
            return "user-" + userId;
        }
    }

    public static class FetchAnyUserCommand implements BatchCommand<BatchContext, Long, String> {
        @Override
        public Set<Long> batchParam(BatchContext context) {
            return Set.of(10L, 20L, 30L);
        }

        @Override
        public BatchStrategy batchStrategy() {
            return BatchStrategy.ANY;
        }

        @Override
        public String run(BatchContext context, Long userId) throws Exception {
            Thread.sleep(10);
            return "any-user-" + userId;
        }
    }

    public static class SummaryCommand implements AsyncCommand<BatchContext, String> {
        @Override
        public String run(BatchContext context) throws Exception {
            Map<Long, String> all = context.getResult(FetchUserBatchCommand.class);
            String joined = all.values().stream().sorted().collect(Collectors.joining(","));
            Map<Long, String> any = context.getResult(FetchAnyUserCommand.class);
            return "all=[" + joined + "], firstAny=" + any.values().iterator().next();
        }
    }

    public static void main(String[] args) throws Exception {
        long start = System.currentTimeMillis();
        try (JobBuilder<BatchContext> builder = new JobBuilder<BatchContext>()) {
            JobRunner<BatchContext> runner = builder
                    .node(FetchUserBatchCommand.class)
                    .node(FetchAnyUserCommand.class)
                    .node(SummaryCommand.class).depend(FetchUserBatchCommand.class, FetchAnyUserCommand.class)
                    .run(new BatchContext());

            String result = runner.getResult(SummaryCommand.class);
            System.out.println("[Batch] " + result);
            System.out.println("[Batch] elapsed " + (System.currentTimeMillis() - start) + "ms");
        }
    }
}
