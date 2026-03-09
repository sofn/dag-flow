package com.lesofn.dagflow

import com.lesofn.dagflow.api.AsyncCommand
import com.lesofn.dagflow.api.SyncCommand
import com.lesofn.dagflow.api.context.DagFlowContext
import com.lesofn.dagflow.test1.Test1Context
import spock.lang.Specification

import java.time.Duration
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

/**
 * Timeout control tests: node-level, command-level, and DAG-level timeout.
 */
class TimeoutSpec extends Specification {

    // ======================== Master Context / Commands ========================

    static class SimpleContext extends DagFlowContext {
        String name
    }

    static class SlowSync implements SyncCommand<SimpleContext, String> {
        @Override
        String run(SimpleContext context) throws Exception {
            TimeUnit.SECONDS.sleep(5)
            return "ok"
        }
    }

    static class SlowAsync implements AsyncCommand<SimpleContext, String> {
        @Override
        String run(SimpleContext context) throws Exception {
            TimeUnit.SECONDS.sleep(5)
            return "ok"
        }
    }

    // ======================== Enhance Context / Commands ========================

    static class FastJob implements AsyncCommand<Test1Context, String> {
        @Override
        String run(Test1Context context) {
            return "fast_result"
        }
    }

    static class SlowJob implements AsyncCommand<Test1Context, String> {
        @Override
        String run(Test1Context context) {
            Thread.sleep(3000)
            return "slow_result"
        }
    }

    static class CommandTimeoutJob implements AsyncCommand<Test1Context, String> {
        @Override
        String run(Test1Context context) {
            Thread.sleep(3000)
            return "should_not_return"
        }

        @Override
        Duration timeout() {
            return Duration.ofMillis(500)
        }
    }

    static class CommandLongTimeoutJob implements AsyncCommand<Test1Context, String> {
        @Override
        String run(Test1Context context) {
            Thread.sleep(3000)
            return "should_not_return"
        }

        @Override
        Duration timeout() {
            return Duration.ofSeconds(5)
        }
    }

    static class MediumSlowJob implements AsyncCommand<Test1Context, String> {
        @Override
        String run(Test1Context context) {
            Thread.sleep(800)
            return "medium_result"
        }
    }

    static class DownstreamJob implements AsyncCommand<Test1Context, String> {
        @Override
        String run(Test1Context context) {
            return "downstream_result"
        }
    }

    // ======================== Master DAG-level timeout tests ========================

    def "DAG timeout throws when sync node blocks"() {
        given:
        def ctx = new SimpleContext(name: "timeout")

        when:
        new JobBuilder<SimpleContext>()
                .dagTimeout(Duration.ofMillis(100))
                .node(SlowSync.class)
                .run(ctx)

        then:
        thrown(ExecutionException)
    }

    def "DAG timeout throws when async node blocks"() {
        given:
        def ctx = new SimpleContext(name: "async-timeout")

        when:
        new JobBuilder<SimpleContext>()
                .dagTimeout(Duration.ofMillis(100))
                .node(SlowAsync.class)
                .run(ctx)

        then:
        thrown(ExecutionException)
    }

    def "DAG timeout does not throw when node finishes in time"() {
        given:
        def ctx = new SimpleContext(name: "timeout-ok")

        when:
        def runner = new JobBuilder<SimpleContext>()
                .dagTimeout(Duration.ofSeconds(2))
                .node("quick", { c -> "ok" } as java.util.function.Function)
                .run(ctx)

        then:
        runner.getResult("quick") == "ok"
    }

    // ======================== Enhance node-level timeout tests ========================

    def "node without timeout completes normally"() {
        given:
        def context = new Test1Context(name: "test")

        when:
        def runner = new JobBuilder<Test1Context>()
                .node(FastJob.class)
                .run(context)

        then:
        runner.getResult(FastJob.class) == "fast_result"
    }

    def "node-level timeout via builder triggers on slow node"() {
        given:
        def context = new Test1Context(name: "test")

        when:
        new JobBuilder<Test1Context>()
                .node(SlowJob.class).timeout(Duration.ofMillis(500))
                .run(context)

        then:
        thrown(ExecutionException)
    }

    def "command-declared timeout triggers on slow node"() {
        given:
        def context = new Test1Context(name: "test")

        when:
        new JobBuilder<Test1Context>()
                .node(CommandTimeoutJob.class)
                .run(context)

        then:
        thrown(ExecutionException)
    }

    def "builder timeout overrides command timeout"() {
        given:
        def context = new Test1Context(name: "test")

        when: "command declares 5s timeout, builder overrides with 500ms"
        new JobBuilder<Test1Context>()
                .node(CommandLongTimeoutJob.class).timeout(Duration.ofMillis(500))
                .run(context)

        then:
        thrown(ExecutionException)
    }

    def "DAG-level timeout triggers when total execution exceeds limit"() {
        given:
        def context = new Test1Context(name: "test")

        when:
        new JobBuilder<Test1Context>()
                .node(SlowJob.class)
                .dagTimeout(Duration.ofMillis(500))
                .run(context)

        then:
        thrown(ExecutionException)
    }

    def "fast node with timeout does not timeout"() {
        given:
        def context = new Test1Context(name: "test")

        when:
        def runner = new JobBuilder<Test1Context>()
                .node(FastJob.class).timeout(Duration.ofSeconds(5))
                .run(context)

        then:
        runner.getResult(FastJob.class) == "fast_result"
    }

    def "timeout on upstream cancels downstream"() {
        given:
        def context = new Test1Context(name: "test")

        when:
        new JobBuilder<Test1Context>()
                .node(SlowJob.class).timeout(Duration.ofMillis(500))
                .node(DownstreamJob.class).depend(SlowJob.class)
                .run(context)

        then:
        thrown(ExecutionException)
    }

    def "DAG timeout with multiple sequential slow nodes"() {
        given:
        def context = new Test1Context(name: "test")

        when:
        new JobBuilder<Test1Context>()
                .node(MediumSlowJob.class)
                .node(DownstreamJob.class).depend(MediumSlowJob.class)
                .dagTimeout(Duration.ofMillis(200))
                .run(context)

        then:
        thrown(ExecutionException)
    }

    def "DAG timeout allows completion when fast enough"() {
        given:
        def context = new Test1Context(name: "test")

        when:
        def runner = new JobBuilder<Test1Context>()
                .node(FastJob.class)
                .dagTimeout(Duration.ofSeconds(5))
                .run(context)

        then:
        runner.getResult(FastJob.class) == "fast_result"
    }
}
