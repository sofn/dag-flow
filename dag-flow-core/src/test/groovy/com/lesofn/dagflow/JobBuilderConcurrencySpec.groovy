package com.lesofn.dagflow

import com.lesofn.dagflow.api.AsyncCommand
import com.lesofn.dagflow.api.context.DagFlowContext
import spock.lang.Specification

import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

/**
 * Regression tests for JobBuilder thread safety.
 */
class JobBuilderConcurrencySpec extends Specification {

    static class ConcurrencyContext extends DagFlowContext {
        int value
    }

    static class InputJob implements AsyncCommand<ConcurrencyContext, Integer> {
        @Override
        Integer run(ConcurrencyContext context) {
            return context.value
        }
    }

    static class DoubleJob implements AsyncCommand<ConcurrencyContext, Integer> {
        @Override
        Integer run(ConcurrencyContext context) {
            def input = context.getResult(InputJob.class)
            return input * 2
        }
    }

    def "concurrent runs on the same builder produce independent results"() {
        given:
        def builder = new JobBuilder<ConcurrencyContext>()
                .node(InputJob.class)
                .node(DoubleJob.class).depend(InputJob.class)

        def threadCount = 10
        def executor = Executors.newFixedThreadPool(threadCount)
        def startLatch = new CountDownLatch(1)
        def tasks = (1..threadCount).collect { i ->
            return {
                startLatch.await()
                def ctx = new ConcurrencyContext(value: i)
                def runner = builder.run(ctx)
                runner.getResult(DoubleJob.class)
            } as Callable
        }

        when:
        startLatch.countDown()
        def futures = executor.invokeAll(tasks)
        def results = futures.collect { it.get() }

        then:
        results.sort() == (1..threadCount).collect { it * 2 }

        cleanup:
        executor.shutdown()
    }

    def "sequential reuse of the same builder returns correct results"() {
        given:
        def builder = new JobBuilder<ConcurrencyContext>()
                .node(InputJob.class)
                .node(DoubleJob.class).depend(InputJob.class)

        when:
        def results = (1..5).collect { i ->
            def ctx = new ConcurrencyContext(value: i)
            def runner = builder.run(ctx)
            runner.getResult(DoubleJob.class)
        }

        then:
        results == (1..5).collect { it * 2 }
    }
}
