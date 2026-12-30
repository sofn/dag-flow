package com.lesofn.dagflow

import com.lesofn.dagflow.api.context.DagFlowContext
import com.lesofn.dagflow.error.DagFlowErrorHandler
import com.lesofn.dagflow.error.ErrorDecision
import spock.lang.Specification
import spock.lang.Timeout
import spock.lang.Unroll

import java.util.concurrent.Callable
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.function.Function

@Timeout(10)
class FailFastCancellationSpec extends Specification {

    static class Ctx extends DagFlowContext {}

    @Unroll
    def 'cancellation preserves the exception and error-handler contract (failFast=#failFast, ignore=#ignore)'() {
        given:
        def started = new CountDownLatch(1)
        def release = new CountDownLatch(1)
        def context = new Ctx()
        def handled = new AtomicReference<Throwable>()
        def builder = new JobBuilder<Ctx>().failFast(failFast)
                .onError({ Ctx ctx, Throwable error ->
                    handled.set(error)
                    ignore ? ErrorDecision.IGNORE : ErrorDecision.RETHROW
                } as DagFlowErrorHandler<Ctx>)
                .node('slow', { Ctx ctx ->
                    started.countDown()
                    release.await(5, TimeUnit.SECONDS)
                    1
                } as Function)
        def worker = Executors.newSingleThreadExecutor()
        def outcome = worker.submit({ ->
            try {
                builder.run(context)
            } catch (ExecutionException failure) {
                // Return the exception to distinguish it from a bare cancellation escaping run().
                failure
            }
        } as Callable)
        assert started.await(3, TimeUnit.SECONDS)

        when:
        context.cancel()
        def result = outcome.get(3, TimeUnit.SECONDS)

        then:
        handled.get() instanceof CancellationException
        if (ignore) {
            assert result instanceof JobRunner
        } else {
            assert result instanceof ExecutionException
            assert result.cause.is(handled.get())
        }

        cleanup:
        release.countDown()
        outcome?.cancel(true)
        worker.shutdownNow()
        builder.close()

        where:
        failFast | ignore
        false    | false
        false    | true
        true     | false
        true     | true
    }
}
