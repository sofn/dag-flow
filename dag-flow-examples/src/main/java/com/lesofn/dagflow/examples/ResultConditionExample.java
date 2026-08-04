package com.lesofn.dagflow.examples;

import com.lesofn.dagflow.JobBuilder;
import com.lesofn.dagflow.JobRunner;
import com.lesofn.dagflow.api.AsyncCommand;
import com.lesofn.dagflow.api.context.DagFlowContext;

/**
 * 结果感知条件执行示例：
 * 依赖节点返回一个折扣值，下游节点根据该值是否满足阈值决定是否执行。
 */
public class ResultConditionExample {

    public static class OrderContext extends DagFlowContext {
        private final long userId;

        public OrderContext(long userId) {
            this.userId = userId;
        }
    }

    public static class DiscountCommand implements AsyncCommand<OrderContext, Integer> {
        @Override
        public Integer run(OrderContext context) throws Exception {
            Thread.sleep(15);
            // VIP user (userId == 1) gets a 30% discount; others get 10%
            return context.userId == 1 ? 30 : 10;
        }
    }

    public static class PremiumGiftCommand implements AsyncCommand<OrderContext, String> {
        @Override
        public String run(OrderContext context) throws Exception {
            return "premium_gift_applied";
        }
    }

    public static class StandardGiftCommand implements AsyncCommand<OrderContext, String> {
        @Override
        public String run(OrderContext context) throws Exception {
            return "standard_gift_applied";
        }
    }

    public static void main(String[] args) throws Exception {
        System.out.println("[ResultCondition] Case 1: VIP user");
        runForUser(1L);

        System.out.println("\n[ResultCondition] Case 2: normal user");
        runForUser(2L);
    }

    private static void runForUser(long userId) throws Exception {
        try (JobBuilder<OrderContext> builder = new JobBuilder<OrderContext>()) {
            JobRunner<OrderContext> runner = builder
                    .node(DiscountCommand.class)
                    .node(PremiumGiftCommand.class)
                    .dependIf(DiscountCommand.class, (ctx, discount) -> discount >= 20)
                    .node(StandardGiftCommand.class)
                    .dependIfNot(DiscountCommand.class, (ctx, discount) -> discount >= 20)
                    .run(new OrderContext(userId));

            System.out.println("[ResultCondition] discount = " + runner.getResult(DiscountCommand.class));
            System.out.println("[ResultCondition] premium gift = " + runner.tryGetResult(PremiumGiftCommand.class).orElse("<skipped>"));
            System.out.println("[ResultCondition] standard gift = " + runner.tryGetResult(StandardGiftCommand.class).orElse("<skipped>"));
        }
    }
}
