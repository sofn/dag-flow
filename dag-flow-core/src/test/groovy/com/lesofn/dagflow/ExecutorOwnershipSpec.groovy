package com.lesofn.dagflow

import com.lesofn.dagflow.api.AsyncCommand
import com.lesofn.dagflow.api.BatchCommand
import com.lesofn.dagflow.api.context.DagFlowContext
import com.lesofn.dagflow.executor.DagFlowExecutor
import com.lesofn.dagflow.executor.DagFlowExecutorConfig
import spock.lang.Specification
import spock.lang.Timeout

import java.time.Duration
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.function.Function

@Timeout(20)
class ExecutorOwnershipSpec extends Specification {

    static class Ctx extends DagFlowContext {}

    static class Degradable implements AsyncCommand<Ctx, String> {
        String run(Ctx c) { 'primary' }
        boolean hasFallback() { true }
        String fallback(Ctx c, Throwable cause) { 'backup' }
    }

    def 'closing one builder does not affect another builder sharing the executor'() {
        given:
        def shared = DagFlowExecutor.defaultExecutor()
        def first = new JobBuilder<Ctx>().executor(shared).node('a', { Ctx c -> 1 } as Function)
        first.run(new Ctx())
        def started = new CountDownLatch(1)
        def second = new JobBuilder<Ctx>().executor(shared)
        def count = Runtime.runtime.availableProcessors() * 3
        count.times { index ->
            second.node('n' + index, { Ctx c -> started.countDown(); Thread.sleep(200); index } as Function)
        }
        def worker = Executors.newSingleThreadExecutor()
        def running = worker.submit({ -> second.run(new Ctx()) } as Callable)
        assert started.await(2, TimeUnit.SECONDS)

        when:
        first.close()

        then:
        running.get(8, TimeUnit.SECONDS).getResult('n' + (count - 1)) == count - 1
        second.run(new Ctx()) != null

        cleanup:
        worker.shutdownNow()
        shared.close()
    }

    def 'running a closed builder fails instead of silently degrading'() {
        given:
        def builder = new JobBuilder<Ctx>().node('model', new Degradable())
        builder.close()

        when:
        builder.run(new Ctx())

        then:
        def failure = thrown(ExecutionException)
        failure.cause instanceof RejectedExecutionException
    }

    def 'running a builder whose caller-supplied pool was shut down fails instead of degrading'() {
        given:
        def pool = Executors.newSingleThreadExecutor()
        def builder = new JobBuilder<Ctx>()
                .executor(DagFlowExecutor.custom(new DagFlowExecutorConfig().asyncExecutor(pool)))
                .node('model', new Degradable())
        builder.run(new Ctx())
        pool.shutdownNow()

        when:
        builder.run(new Ctx())

        then:
        def failure = thrown(ExecutionException)
        failure.cause instanceof RejectedExecutionException

        cleanup:
        builder.close()
    }

    def 'a late rejection does not discard a timeout fallback already running'() {
        given:
        def release = new CountDownLatch(1)
        def pool = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<Runnable>(1), { task, executor ->
            Thread.sleep(300)
            throw new RejectedExecutionException('late')
        })
        2.times { pool.execute({ -> release.await(10, TimeUnit.SECONDS) } as Runnable) }
        def command = new Degradable() {
            String fallback(Ctx c, Throwable cause) { Thread.sleep(500); 'backup' }
        }
        def builder = new JobBuilder<Ctx>()
                .executor(DagFlowExecutor.custom(new DagFlowExecutorConfig().asyncExecutor(pool)))
                .node('model', command).timeout(Duration.ofMillis(100))

        expect:
        builder.run(new Ctx()).getResult('model') == 'backup'

        cleanup:
        release.countDown()
        builder.close()
        pool.shutdownNow()
    }

    static class DegradableBatch implements BatchCommand<Ctx, Integer, Integer> {
        Executor pool
        String mode
        volatile Throwable cause

        Set<Integer> batchParam(Ctx c) {
            if (mode == 'params') throw new IllegalStateException('params')
            (0..<(mode == 'reject' ? 50 : 3)).toSet()
        }
        Executor executor() { pool }
        Integer run(Ctx c, Integer item) {
            if (mode == 'fail') throw new IllegalStateException('503')
            Thread.sleep(5)
            item
        }
        boolean hasFallback() { true }
        Map<Integer, Integer> fallback(Ctx c, Throwable failure) {
            cause = failure
            [7: 7]
        }
    }

    def 'a failed batch uses its fallback (#mode)'() {
        given:
        def pool = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<Runnable>(4))
        def command = new DegradableBatch(pool: pool, mode: mode)
        def builder = new JobBuilder<Ctx>().node('batch', command)

        expect:
        builder.run(new Ctx()).getResult('batch') == [7: 7]
        expected.isInstance(command.cause)

        cleanup:
        builder.close()
        pool.shutdownNow()

        where:
        mode     | expected
        'fail'   | IllegalStateException
        'reject' | RejectedExecutionException
        'params' | IllegalStateException
    }
}
