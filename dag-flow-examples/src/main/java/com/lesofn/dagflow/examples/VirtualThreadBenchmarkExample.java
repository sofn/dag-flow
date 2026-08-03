package com.lesofn.dagflow.examples;

import com.lesofn.dagflow.JobBuilder;
import com.lesofn.dagflow.JobRunner;
import com.lesofn.dagflow.api.context.DagFlowContext;

import java.util.function.Function;

/**
 * 虚拟线程对比示例
 * <p>
 * 构建一个包含 50 个无依赖 I/O 节点的 DAG，分别使用平台线程池和虚拟线程执行，比较耗时。
 */
public class VirtualThreadBenchmarkExample {

    public static class BenchContext extends DagFlowContext {
    }

    public static void main(String[] args) throws Exception {
        int nodeCount = 50;

        // Platform threads
        long platformStart = System.currentTimeMillis();
        try (JobBuilder<BenchContext> builder = new JobBuilder<>()) {
            for (int i = 0; i < nodeCount; i++) {
                String name = "platform_" + i;
                builder.node(name, (Function<BenchContext, Integer>) c -> {
                    try {
                        Thread.sleep(20);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                    return 1;
                });
            }
            JobRunner<BenchContext> runner = builder.run(new BenchContext());
            Integer sample = runner.getResult("platform_0");
            System.out.println("[VirtualThread] platform threads: " + (System.currentTimeMillis() - platformStart) + "ms, sample=" + sample);
        }

        // Virtual threads
        long virtualStart = System.currentTimeMillis();
        try (JobBuilder<BenchContext> builder = new JobBuilder<BenchContext>().useVirtualThreads()) {
            for (int i = 0; i < nodeCount; i++) {
                String name = "virtual_" + i;
                builder.node(name, (Function<BenchContext, Integer>) c -> {
                    try {
                        Thread.sleep(20);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                    return 1;
                });
            }
            JobRunner<BenchContext> runner = builder.run(new BenchContext());
            Integer sample = runner.getResult("virtual_0");
            System.out.println("[VirtualThread] virtual threads:  " + (System.currentTimeMillis() - virtualStart) + "ms, sample=" + sample);
        }
    }
}
