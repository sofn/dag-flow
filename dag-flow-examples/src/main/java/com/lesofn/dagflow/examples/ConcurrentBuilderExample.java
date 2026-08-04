package com.lesofn.dagflow.examples;

import com.lesofn.dagflow.JobBuilder;
import com.lesofn.dagflow.JobRunner;
import com.lesofn.dagflow.api.AsyncCommand;
import com.lesofn.dagflow.api.context.DagFlowContext;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;

/**
 * 线程安全 Builder 示例：
 * 同一个 {@link JobBuilder} 被多个线程并发调用，每个请求独立计算结果。
 */
public class ConcurrentBuilderExample {

    public static class RequestContext extends DagFlowContext {
        private final int requestId;

        public RequestContext(int requestId) {
            this.requestId = requestId;
        }
    }

    public static class PrepareCommand implements AsyncCommand<RequestContext, Integer> {
        @Override
        public Integer run(RequestContext context) throws Exception {
            Thread.sleep(10);
            return context.requestId * 10;
        }
    }

    public static class FinalCommand implements AsyncCommand<RequestContext, Integer> {
        @Override
        public Integer run(RequestContext context) throws Exception {
            Integer prepared = context.getResult(PrepareCommand.class);
            return prepared + 1;
        }
    }

    public static void main(String[] args) throws Exception {
        int threadCount = 10;
        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        CountDownLatch startLatch = new CountDownLatch(1);

        // Share a single builder across multiple threads
        JobBuilder<RequestContext> sharedBuilder = new JobBuilder<RequestContext>()
                .node(PrepareCommand.class)
                .node(FinalCommand.class).depend(PrepareCommand.class);

        List<Future<Integer>> futures = new ArrayList<>();
        for (int i = 0; i < threadCount; i++) {
            final int id = i + 1;
            Callable<Integer> task = () -> {
                startLatch.await();
                JobRunner<RequestContext> runner = sharedBuilder.run(new RequestContext(id));
                return runner.getResult(FinalCommand.class);
            };
            futures.add(executor.submit(task));
        }

        long start = System.currentTimeMillis();
        startLatch.countDown();

        List<Integer> results = new ArrayList<>();
        for (Future<Integer> future : futures) {
            results.add(future.get(5, TimeUnit.SECONDS));
        }

        executor.shutdown();
        executor.awaitTermination(5, TimeUnit.SECONDS);

        results.sort(Integer::compareTo);
        System.out.println("[ConcurrentBuilder] results: " + results);
        System.out.println("[ConcurrentBuilder] expected:  [11, 21, 31, 41, 51, 61, 71, 81, 91, 101]");
        System.out.println("[ConcurrentBuilder] elapsed " + (System.currentTimeMillis() - start) + "ms");
    }
}
