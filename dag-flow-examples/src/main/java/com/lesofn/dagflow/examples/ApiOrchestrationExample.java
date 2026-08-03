package com.lesofn.dagflow.examples;

import com.lesofn.dagflow.JobBuilder;
import com.lesofn.dagflow.JobRunner;
import com.lesofn.dagflow.api.AsyncCommand;
import com.lesofn.dagflow.api.CalcCommand;
import com.lesofn.dagflow.api.SyncCommand;
import com.lesofn.dagflow.api.context.DagFlowContext;

import java.time.Duration;
import java.util.concurrent.ExecutionException;

/**
 * API 编排示例：Fallback 与 Timeout
 * <p>
 * 1. 并行查询用户和订单，聚合后调用风控接口。风控接口抛出业务异常，通过 fallback 返回降级结果。
 * 2. 单独演示节点级 timeout：慢节点设置 50ms 超时，整体 DAG 抛 ExecutionException。
 */
public class ApiOrchestrationExample {

    public static class ApiContext extends DagFlowContext {
        private final String userId;

        public ApiContext(String userId) {
            this.userId = userId;
        }
    }

    public static class UserCommand implements AsyncCommand<ApiContext, String> {
        @Override
        public String run(ApiContext context) throws Exception {
            Thread.sleep(20);
            return "user:" + context.userId;
        }
    }

    public static class OrdersCommand implements AsyncCommand<ApiContext, Integer> {
        @Override
        public Integer run(ApiContext context) throws Exception {
            Thread.sleep(25);
            return 3;
        }
    }

    public static class EnrichCommand implements CalcCommand<ApiContext, String> {
        @Override
        public String run(ApiContext context) throws Exception {
            String user = context.getResult(UserCommand.class);
            Integer orders = context.getResult(OrdersCommand.class);
            return user + ", orders=" + orders;
        }
    }

    public static class RiskCommand implements AsyncCommand<ApiContext, String> {
        @Override
        public String run(ApiContext context) throws Exception {
            // 模拟第三方风控不可用
            throw new RuntimeException("risk service unavailable");
        }

        @Override
        public boolean hasFallback() {
            return true;
        }

        @Override
        public String fallback(ApiContext context, Throwable cause) {
            return "risk:fallback";
        }
    }

    public static class NotifyCommand implements SyncCommand<ApiContext, String> {
        @Override
        public String run(ApiContext context) throws Exception {
            String profile = context.getResult(EnrichCommand.class);
            String risk = context.getResult(RiskCommand.class);
            return "notify -> profile=" + profile + ", risk=" + risk;
        }
    }

    public static class SlowCommand implements AsyncCommand<ApiContext, String> {
        @Override
        public String run(ApiContext context) throws Exception {
            Thread.sleep(200);
            return "slow_result";
        }

        @Override
        public Duration timeout() {
            return Duration.ofMillis(50);
        }
    }

    public static void main(String[] args) throws Exception {
        // 1. fallback 示例
        long start = System.currentTimeMillis();
        try (JobBuilder<ApiContext> builder = new JobBuilder<ApiContext>()) {
            JobRunner<ApiContext> runner = builder
                    .node(UserCommand.class)
                    .node(OrdersCommand.class)
                    .node(EnrichCommand.class).depend(UserCommand.class, OrdersCommand.class)
                    .node(RiskCommand.class).depend(EnrichCommand.class)
                    .node(NotifyCommand.class).depend(EnrichCommand.class, RiskCommand.class)
                    .run(new ApiContext("U12345"));

            String result = runner.getResult(NotifyCommand.class);
            System.out.println("[Api-Fallback] " + result);
            System.out.println("[Api-Fallback] elapsed " + (System.currentTimeMillis() - start) + "ms");
        }

        // 2. timeout 示例
        try (JobBuilder<ApiContext> builder = new JobBuilder<ApiContext>()) {
            builder.node(SlowCommand.class).run(new ApiContext("U12345"));
            System.out.println("[Api-Timeout] unexpected success");
        } catch (ExecutionException e) {
            System.out.println("[Api-Timeout] expected timeout: " + e.getCause().getClass().getSimpleName());
        }
    }
}
