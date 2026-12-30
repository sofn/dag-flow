package com.lesofn.dagflow

import com.lesofn.dagflow.api.AsyncCommand
import com.lesofn.dagflow.api.CalcCommand
import com.lesofn.dagflow.api.DagFlowCommand
import com.lesofn.dagflow.api.context.DagFlowContext
import com.lesofn.dagflow.executor.DagFlowExecutor
import com.lesofn.dagflow.executor.DagFlowExecutorConfig
import com.lesofn.dagflow.model.DagNode
import spock.lang.Specification
import spock.lang.Timeout
import spock.lang.Unroll

import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Predicate

@Timeout(10)
class NodeFallbackRaceSpec extends Specification {

    static class Ctx extends DagFlowContext {}

    static abstract class FailingCommand implements DagFlowCommand<Ctx, String> {
        final AtomicInteger attempts = new AtomicInteger()
        final AtomicInteger fallbackCalls = new AtomicInteger()
        final CountDownLatch fallbackEntered = new CountDownLatch(1)
        final CountDownLatch releaseFallback = new CountDownLatch(1)
        volatile Throwable fallbackCause

        String run(Ctx context) {
            attempts.incrementAndGet()
            throw new IllegalStateException('primary failed')
        }

        boolean hasFallback() { true }

        String fallback(Ctx context, Throwable cause) {
            fallbackCause = cause
            fallbackCalls.incrementAndGet()
            fallbackEntered.countDown()
            assert releaseFallback.await(5, TimeUnit.SECONDS)
            'backup'
        }
    }

    static class FailingAsync extends FailingCommand implements AsyncCommand<Ctx, String> {}

    static class FailingCalc extends FailingCommand implements CalcCommand<Ctx, String> {}

    @Unroll
    def 'a #kind failure resuming after retryWhen cannot overwrite its timeout fallback'() {
        given:
        def pool = Executors.newSingleThreadExecutor()
        def shared = DagFlowExecutor.custom(new DagFlowExecutorConfig().asyncExecutor(pool).calcExecutor(pool))
        def schedulerBlocked = new CountDownLatch(1)
        def releaseTimeout = new CountDownLatch(1)
        shared.scheduler().execute({ ->
            schedulerBlocked.countDown()
            assert releaseTimeout.await(5, TimeUnit.SECONDS)
        } as Runnable)
        assert schedulerBlocked.await(3, TimeUnit.SECONDS)
        def predicateEntered = new CountDownLatch(1)
        def releasePredicate = new CountDownLatch(1)
        def predicateResumed = new CountDownLatch(1)
        def node = new DagNode<Ctx, FailingCommand>('node', command)
        node.setDagFlowExecutor(shared)
        node.setTimeout(Duration.ofMillis(1))
        node.setMaxRetries(1)
        node.setRetryDelay(Duration.ofMinutes(1))
        node.setRetryWhen({ Throwable failure ->
            assert failure instanceof IllegalStateException
            // Pause after the failure's initial stopping guard, before it chooses fallback.
            predicateEntered.countDown()
            boolean interrupted = false
            try {
                while (true) {
                    try {
                        if (!releasePredicate.await(5, TimeUnit.SECONDS)) {
                            throw new IllegalStateException('retry predicate gate timed out')
                        }
                        break
                    } catch (InterruptedException ignored) {
                        interrupted = true
                    }
                }
            } finally {
                if (interrupted) Thread.currentThread().interrupt()
            }
            predicateResumed.countDown()
            false
        } as Predicate<Throwable>)
        def result = node.startNode(new Ctx())
        assert predicateEntered.await(3, TimeUnit.SECONDS)

        when: 'timeout owns the fallback before the retry predicate returns false'
        releaseTimeout.countDown()
        assert command.fallbackEntered.await(3, TimeUnit.SECONDS)
        releasePredicate.countDown()
        // The same worker's sentinel runs only after the resumed failure path has finished.
        pool.submit({ -> } as Runnable).get(3, TimeUnit.SECONDS)

        then:
        predicateResumed.await(3, TimeUnit.SECONDS)
        !result.isDone()
        command.fallbackCause instanceof TimeoutException
        command.fallbackCause.message == 'Node timed out: node'
        command.fallbackCalls.get() == 1
        command.attempts.get() == 1

        when:
        command.releaseFallback.countDown()

        then:
        result.get(3, TimeUnit.SECONDS) == 'backup'
        command.fallbackCalls.get() == 1
        command.attempts.get() == 1

        cleanup:
        releaseTimeout.countDown()
        releasePredicate.countDown()
        command.releaseFallback.countDown()
        node.cancel()
        shared.close()
        pool.shutdownNow()

        where:
        kind    | command
        'async' | new FailingAsync()
        'calc'  | new FailingCalc()
    }
}
