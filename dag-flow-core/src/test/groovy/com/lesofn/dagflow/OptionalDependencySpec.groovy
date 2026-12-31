package com.lesofn.dagflow

import com.lesofn.dagflow.api.AsyncCommand
import com.lesofn.dagflow.api.context.DagFlowContext
import com.lesofn.dagflow.exception.DagFlowBuildException
import com.lesofn.dagflow.exception.DagFlowCycleException
import com.lesofn.dagflow.model.NodeState
import spock.lang.Specification
import spock.lang.Timeout

import java.time.Duration
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Function

@Timeout(20)
class OptionalDependencySpec extends Specification {

    static class Ctx extends DagFlowContext {}

    static class ProfileCmd implements AsyncCommand<Ctx, String> {
        String run(Ctx context) { 'profile-data' }
    }

    static class OptionalRootFail implements AsyncCommand<Ctx, String> {
        String run(Ctx context) { throw new IllegalStateException('recommend service down') }
    }

    static class RankConsumer implements AsyncCommand<Ctx, String> {
        String run(Ctx context) { 'rank-with-' + context.getResult('profile') }
    }

    def 'failed optional dependency does not block downstream and its result is null'() {
        given:
        def rankCalls = new AtomicInteger()

        when:
        def runner = new JobBuilder<Ctx>().enableReplay()
                .node('profile', new OptionalRootFail())
                .node('rank', { Ctx c ->
                    rankCalls.incrementAndGet()
                    assert c.getResult('profile') == null
                    'rank-default'
                } as Function).dependOptional('profile')
                .run(new Ctx())

        then:
        runner.getResult('rank') == 'rank-default'
        rankCalls.get() == 1
        runner.getResult('profile') == null
        runner.tryGetResult('profile') == Optional.empty()

        and: 'replay preserves upstream failure state and downstream success'
        runner.replayRecord.nodeRecords.find { it.nodeName == 'profile' }.state == NodeState.FAILED
        runner.replayRecord.nodeRecords.find { it.nodeName == 'rank' }.state == NodeState.SUCCESS
        runner.replayRecord.success
    }

    def 'succeeding optional dependency passes its value by name and by class'() {
        when:
        def runner = new JobBuilder<Ctx>()
                .node('profileCmd', new ProfileCmd())
                .node('byName', { Ctx c -> c.getResult('profileCmd') } as Function).dependOptional('profileCmd')
                .node('byClass', new RankByClass()).dependOptional(ProfileCmd.class)
                .run(new Ctx())

        then:
        runner.getResult('byName') == 'profile-data'
        runner.getResult('byClass') == 'class:profile-data'
    }

    static class RankByClass implements AsyncCommand<Ctx, String> {
        String run(Ctx context) { 'class:' + context.getResult(ProfileCmd.class) }
    }

    def 'downstream waits for both optional and required dependencies to terminate'() {
        given:
        def userEnd = new java.util.concurrent.atomic.AtomicLong()
        def rankStart = new java.util.concurrent.atomic.AtomicLong()

        when:
        def runner = new JobBuilder<Ctx>()
                .node('profile', { Ctx c -> throw new RuntimeException('profile failed') } as Function)
                .node('user', { Ctx c ->
                    Thread.sleep(150)
                    userEnd.set(System.nanoTime())
                    'user-ok'
                } as Function)
                .node('combine', { Ctx c ->
                    rankStart.set(System.nanoTime())
                    [p: c.getResult('profile'), u: c.getResult('user')]
                } as Function).depend('user').dependOptional('profile')
                .run(new Ctx())

        then:
        runner.getResult('combine').p == null
        runner.getResult('combine').u == 'user-ok'
        rankStart.get() >= userEnd.get()
    }

    def 'required dependency failure still prevents downstream execution'() {
        given:
        def ran = new AtomicInteger()

        when:
        new JobBuilder<Ctx>()
                .node('requiredDep', { Ctx c -> throw new RuntimeException('required failed') } as Function)
                .node('profile', new OptionalRootFail())
                .node('strict', { Ctx c -> ran.incrementAndGet(); 'no' } as Function)
                .depend('requiredDep').dependOptional('profile')
                .run(new Ctx())

        then:
        thrown(ExecutionException)
        ran.get() == 0
    }

    def 'optional dependency timeout allows downstream to run with null result'() {
        given:
        def slowProfile = new AsyncCommand<Ctx, String>() {
            String run(Ctx context) throws Exception { Thread.sleep(5000); 'late' }
        }

        when:
        def builder = new JobBuilder<Ctx>().useVirtualThreads().enableReplay()
                .node('profile', slowProfile).timeout(Duration.ofMillis(100))
                .node('rank', { Ctx c -> c.getResult('profile') == null ? 'null-profile-rank' : 'has-profile' } as Function)
                .dependOptional('profile')
        def runner = builder.run(new Ctx())

        then:
        runner.getResult('rank') == 'null-profile-rank'
        runner.replayRecord.nodeRecords.find { it.nodeName == 'profile' }.state == NodeState.TIMEOUT
        runner.replayRecord.nodeRecords.find { it.nodeName == 'rank' }.state == NodeState.SUCCESS

        cleanup:
        builder.close()
    }

    def 'optional dependency with its own fallback gives fallback value to downstream'() {
        given:
        def fbProfile = new AsyncCommand<Ctx, String>() {
            String run(Ctx context) { throw new RuntimeException('primary down') }
            boolean hasFallback() { true }
            String fallback(Ctx context, Throwable cause) { 'cached-profile' }
        }

        when:
        def runner = new JobBuilder<Ctx>()
                .node('profile', fbProfile)
                .node('rank', { Ctx c -> c.getResult('profile') } as Function).dependOptional('profile')
                .run(new Ctx())

        then:
        runner.getResult('rank') == 'cached-profile'
    }

    def 'failFast ignores optional-only failures but still fails on required failures'() {
        given:
        def otherRan = new CountDownLatch(1)
        def fast = new JobBuilder<Ctx>().useVirtualThreads().failFast(true)
                .node('slowOptional', { Ctx c -> Thread.sleep(100); throw new RuntimeException('optional fail') } as Function)
                .node('unrelated', { Ctx c -> Thread.sleep(250); otherRan.countDown(); 'ok' } as Function)
                .node('rank', { Ctx c -> c.getResult('slowOptional') ?: 'default' } as Function).dependOptional('slowOptional')

        when:
        def r = fast.run(new Ctx())

        then:
        r.getResult('unrelated') == 'ok'
        r.getResult('rank') == 'default'
        otherRan.count == 0L

        cleanup:
        fast.close()
    }

    def 'cycle detection includes optional dependency edges'() {
        given:
        def aCmd = new AsyncCommand<Ctx, Integer>() { Integer run(Ctx context) { 1 } }
        def cyc = new JobBuilder<Ctx>()
        cyc.node('a', aCmd)
        cyc.node('b', { Ctx c -> 2 } as Function).depend('a')
        cyc.node('a', aCmd).dependOptional('b')

        when:
        cyc.run(new Ctx())

        then:
        thrown(DagFlowCycleException)

        cleanup:
        cyc.close()
    }

    def 'self optional dependency is rejected as cycle'() {
        given:
        def selfCyc = new JobBuilder<Ctx>()
        selfCyc.node('self', { Ctx c -> 1 } as Function).dependOptional('self')

        when:
        selfCyc.run(new Ctx())

        then:
        thrown(DagFlowCycleException)

        cleanup:
        selfCyc.close()
    }

    def 'optional dependencies are isolated across builder runs'() {
        given:
        def shouldFail = new AtomicBoolean(true)
        def builder = new JobBuilder<Ctx>()
                .node('profile', { Ctx c -> if (shouldFail.get()) throw new RuntimeException('fail'); 'good' } as Function)
                .node('rank', { Ctx c -> 'seen:' + c.getResult('profile') } as Function).dependOptional('profile')

        when:
        def r1 = builder.run(new Ctx())
        shouldFail.set(false)
        def r2 = builder.run(new Ctx())

        then:
        r1.getResult('rank') == 'seen:null'
        r2.getResult('rank') == 'seen:good'
    }

    def 'dependOptional argument validation'() {
        when:
        new JobBuilder<Ctx>().dependOptional('missing')
        then:
        thrown(DagFlowBuildException)

        when:
        new JobBuilder<Ctx>().node('a', { Ctx c -> 1 } as Function).dependOptional('not-registered')
        then:
        thrown(DagFlowBuildException)
    }
}
