package com.lesofn.dagflow

import com.lesofn.dagflow.api.AsyncCommand
import com.lesofn.dagflow.api.context.DagFlowContext
import spock.lang.Specification

import java.util.concurrent.ExecutionException
import java.util.concurrent.atomic.AtomicInteger

/**
 * Verify that a downstream node is NOT executed when its dependency fails.
 */
class FailurePropagationSpec extends Specification {

    static class Ctx extends DagFlowContext {
        String name
    }

    static class AlwaysFail implements AsyncCommand<Ctx, String> {
        @Override
        String run(Ctx context) {
            throw new RuntimeException("parent failure")
        }
    }

    static class ChildThatShouldNotRun implements AsyncCommand<Ctx, String> {
        static final AtomicInteger runCount = new AtomicInteger(0)

        @Override
        String run(Ctx context) {
            runCount.incrementAndGet()
            return "child"
        }
    }

    static class SlowChildThatShouldNotRun implements AsyncCommand<Ctx, String> {
        static final AtomicInteger runCount = new AtomicInteger(0)

        @Override
        String run(Ctx context) throws InterruptedException {
            runCount.incrementAndGet()
            Thread.sleep(5000)
            return "slow child"
        }
    }

    def setup() {
        ChildThatShouldNotRun.runCount.set(0)
        SlowChildThatShouldNotRun.runCount.set(0)
    }

    def "downstream node is not executed when dependency fails"() {
        given:
        def ctx = new Ctx(name: "test")

        when:
        new JobBuilder<Ctx>()
                .node(AlwaysFail.class)
                .node(ChildThatShouldNotRun.class).depend(AlwaysFail.class)
                .run(ctx)

        then:
        thrown(ExecutionException)
        ChildThatShouldNotRun.runCount.get() == 0
    }

    def "ExecutionException is not delayed by slow downstream node"() {
        given:
        def ctx = new Ctx(name: "test")
        def start = System.currentTimeMillis()

        when:
        new JobBuilder<Ctx>()
                .node(AlwaysFail.class)
                .node(SlowChildThatShouldNotRun.class).depend(AlwaysFail.class)
                .run(ctx)

        then:
        thrown(ExecutionException)
        SlowChildThatShouldNotRun.runCount.get() == 0
        System.currentTimeMillis() - start < 1000
    }
}
