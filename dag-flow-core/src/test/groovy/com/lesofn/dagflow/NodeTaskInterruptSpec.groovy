package com.lesofn.dagflow

import spock.lang.Specification
import spock.lang.Timeout

import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@Timeout(10)
class NodeTaskInterruptSpec extends Specification {

    private static final Class<?> NODE_TASK = Class.forName('com.lesofn.dagflow.model.DagNode$NodeTask')

    static FutureTask<Void> nodeTask(Runnable work) {
        def constructor = NODE_TASK.getDeclaredConstructor(Runnable)
        constructor.setAccessible(true)
        constructor.newInstance(work) as FutureTask<Void>
    }

    static void stop(FutureTask<Void> task) {
        def method = NODE_TASK.getDeclaredMethod('stop')
        method.setAccessible(true)
        method.invoke(task)
    }

    def 'cancellation at runner publication clears its interrupt on the caller'() {
        given:
        def started = new CountDownLatch(1)
        def release = new CountDownLatch(1)
        def task = nodeTask({ ->
            started.countDown()
            try {
                if (!release.await(5, TimeUnit.SECONDS)) throw new IllegalStateException('work timed out')
            } catch (InterruptedException ignored) {
                // Model a client that restores the framework's interrupt before returning.
                Thread.currentThread().interrupt()
            }
        } as Runnable)
        def caller = Executors.newSingleThreadExecutor()
        def outcome = caller.submit({ ->
            task.run()
            Thread.interrupted()
        } as Callable<Boolean>)
        assert started.await(3, TimeUnit.SECONDS)

        when:
        // Model stop observing the wrapper's runner before run publishes it, while
        // FutureTask.cancel already sees its active runner. Only the wrapper field is changed.
        def runnerField = NODE_TASK.getDeclaredField('runner')
        runnerField.setAccessible(true)
        runnerField.set(task, null)
        stop(task)

        then:
        !outcome.get(3, TimeUnit.SECONDS)
        task.isCancelled()

        cleanup:
        release.countDown()
        caller.shutdownNow()
    }

    def 'running a previously cancelled task preserves a caller interrupt'() {
        given:
        def calls = new AtomicInteger()
        def task = nodeTask({ -> calls.incrementAndGet() } as Runnable)
        stop(task)
        def caller = Executors.newSingleThreadExecutor()

        when:
        def preserved = caller.submit({ ->
            Thread.currentThread().interrupt()
            task.run()
            Thread.interrupted()
        } as Callable<Boolean>).get(3, TimeUnit.SECONDS)

        then:
        preserved
        calls.get() == 0
        task.isCancelled()

        cleanup:
        caller.shutdownNow()
    }
}
