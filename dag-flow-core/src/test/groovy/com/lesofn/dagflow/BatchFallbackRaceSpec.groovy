package com.lesofn.dagflow

import com.lesofn.dagflow.api.BatchCommand
import com.lesofn.dagflow.api.context.DagFlowContext
import com.lesofn.dagflow.executor.DagFlowExecutor
import com.lesofn.dagflow.executor.DagFlowExecutorConfig
import com.lesofn.dagflow.model.DagNode
import spock.lang.Specification
import spock.lang.Timeout

import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger

@Timeout(10)
class BatchFallbackRaceSpec extends Specification {

    static class Ctx extends DagFlowContext {}

    static class FailingBatch implements BatchCommand<Ctx, Integer, Integer> {
        final CountDownLatch failurePaused = new CountDownLatch(1)
        final CountDownLatch releaseFailure = new CountDownLatch(1)
        final CountDownLatch failureResumed = new CountDownLatch(1)
        final CountDownLatch fallbackEntered = new CountDownLatch(1)
        final CountDownLatch releaseFallback = new CountDownLatch(1)
        final AtomicInteger fallbackCalls = new AtomicInteger()
        volatile Thread failureThread
        volatile Throwable fallbackCause

        Set<Integer> batchParam(Ctx context) { [1] as Set }

        Integer run(Ctx context, Integer item) {
            failureThread = Thread.currentThread()
            throw new IllegalStateException('batch failed')
        }

        boolean hasFallback() {
            if (Thread.currentThread() == failureThread) {
                // Pause failure after its stopping guard, before it claims the fallback.
                failurePaused.countDown()
                boolean interrupted = false
                try {
                    while (true) {
                        try {
                            assert releaseFailure.await(5, TimeUnit.SECONDS)
                            break
                        } catch (InterruptedException ignored) {
                            interrupted = true
                        }
                    }
                } finally {
                    if (interrupted) Thread.currentThread().interrupt()
                }
                failureResumed.countDown()
            }
            true
        }

        Map<Integer, Integer> fallback(Ctx context, Throwable cause) {
            fallbackCause = cause
            fallbackCalls.incrementAndGet()
            fallbackEntered.countDown()
            assert releaseFallback.await(5, TimeUnit.SECONDS)
            [7: 7]
        }
    }

    def 'a batch failure cannot discard the fallback already claimed by its timeout'() {
        given:
        def pool = Executors.newSingleThreadExecutor()
        def shared = DagFlowExecutor.custom(new DagFlowExecutorConfig().asyncExecutor(pool))
        def schedulerBlocked = new CountDownLatch(1)
        def releaseTimeout = new CountDownLatch(1)
        // Keep the single scheduler thread occupied until the failure is at the race point.
        shared.scheduler().execute({ ->
            schedulerBlocked.countDown()
            assert releaseTimeout.await(5, TimeUnit.SECONDS)
        } as Runnable)
        assert schedulerBlocked.await(3, TimeUnit.SECONDS)
        def command = new FailingBatch()
        def node = new DagNode<Ctx, FailingBatch>('batch', command)
        node.setDagFlowExecutor(shared)
        node.setTimeout(Duration.ofMillis(1))
        def result = node.startNode(new Ctx())
        assert command.failurePaused.await(3, TimeUnit.SECONDS)

        when: 'the timeout claims the fallback before the failure resumes'
        releaseTimeout.countDown()
        assert command.fallbackEntered.await(3, TimeUnit.SECONDS)
        command.releaseFailure.countDown()
        // A sentinel on the same worker proves that the resumed failure has finished.
        pool.submit({ -> } as Runnable).get(3, TimeUnit.SECONDS)

        then:
        command.failureResumed.await(3, TimeUnit.SECONDS)
        !result.isDone()
        command.fallbackCause instanceof TimeoutException
        command.fallbackCalls.get() == 1

        when:
        command.releaseFallback.countDown()

        then:
        result.get(3, TimeUnit.SECONDS) == [7: 7]
        command.fallbackCalls.get() == 1

        cleanup:
        releaseTimeout.countDown()
        command.releaseFailure.countDown()
        command.releaseFallback.countDown()
        node.cancel()
        shared.close()
        pool.shutdownNow()
    }
}
