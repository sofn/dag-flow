package com.lesofn.dagflow.examples;

import com.lesofn.dagflow.JobBuilder;
import com.lesofn.dagflow.JobRunner;
import com.lesofn.dagflow.api.AsyncCommand;
import com.lesofn.dagflow.api.CalcCommand;
import com.lesofn.dagflow.api.SyncCommand;
import com.lesofn.dagflow.api.context.DagFlowContext;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 电商订单价格计算示例
 * <p>
 * 并行查询商品、库存、用户优惠券，然后计算最终价格，最后同步生成小票。
 */
public class EcommercePricingExample {

    public static class OrderContext extends DagFlowContext {
        private final long productId;
        private final long userId;

        public OrderContext(long productId, long userId) {
            this.productId = productId;
            this.userId = userId;
        }
    }

    public static class ProductPriceCommand implements AsyncCommand<OrderContext, BigDecimal> {
        @Override
        public BigDecimal run(OrderContext context) throws Exception {
            // 模拟 RPC 查询
            Thread.sleep(30);
            return BigDecimal.valueOf(199.00);
        }
    }

    public static class StockCommand implements AsyncCommand<OrderContext, Integer> {
        @Override
        public Integer run(OrderContext context) throws Exception {
            Thread.sleep(20);
            return 10;
        }
    }

    public static class CouponCommand implements AsyncCommand<OrderContext, BigDecimal> {
        @Override
        public BigDecimal run(OrderContext context) throws Exception {
            Thread.sleep(25);
            return BigDecimal.valueOf(20.00);
        }
    }

    public static class FinalPriceCommand implements CalcCommand<OrderContext, BigDecimal> {
        @Override
        public BigDecimal run(OrderContext context) throws Exception {
            BigDecimal price = context.getResult(ProductPriceCommand.class);
            BigDecimal coupon = context.getResult(CouponCommand.class);
            Integer stock = context.getResult(StockCommand.class);
            if (stock <= 0) {
                throw new IllegalStateException("out of stock");
            }
            return price.subtract(coupon).setScale(2, RoundingMode.HALF_UP);
        }
    }

    public static class ReceiptCommand implements SyncCommand<OrderContext, String> {
        @Override
        public String run(OrderContext context) throws Exception {
            BigDecimal price = context.getResult(ProductPriceCommand.class);
            BigDecimal coupon = context.getResult(CouponCommand.class);
            BigDecimal finalPrice = context.getResult(FinalPriceCommand.class);
            return String.format("商品: %s, 优惠券: -%s, 实付: %s", price, coupon, finalPrice);
        }
    }

    public static void main(String[] args) throws Exception {
        long start = System.currentTimeMillis();
        try (JobBuilder<OrderContext> builder = new JobBuilder<OrderContext>()) {
            JobRunner<OrderContext> runner = builder
                    .node(ProductPriceCommand.class)
                    .node(StockCommand.class)
                    .node(CouponCommand.class)
                    .node(FinalPriceCommand.class).depend(ProductPriceCommand.class, StockCommand.class, CouponCommand.class)
                    .node(ReceiptCommand.class).depend(FinalPriceCommand.class)
                    .run(new OrderContext(1001L, 42L));

            String receipt = runner.getResult(ReceiptCommand.class);
            System.out.println("[Ecommerce] " + receipt);
            System.out.println("[Ecommerce] elapsed " + (System.currentTimeMillis() - start) + "ms");
        }
    }
}
