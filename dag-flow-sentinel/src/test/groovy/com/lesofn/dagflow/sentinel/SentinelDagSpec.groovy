package com.lesofn.dagflow.sentinel

import com.alibaba.csp.sentinel.slots.block.RuleConstant
import com.alibaba.csp.sentinel.slots.block.flow.FlowRule
import com.alibaba.csp.sentinel.slots.block.flow.FlowRuleManager
import com.lesofn.dagflow.api.context.DagFlowContext
import spock.lang.Specification

import java.util.concurrent.ExecutionException

/**
 * Sentinel integration tests.
 */
class SentinelDagSpec extends Specification {

    static class SimpleContext extends DagFlowContext {
        String name
    }

    def setup() {
        // Ensure a clean rule set for every test
        FlowRuleManager.loadRules([])
        com.alibaba.csp.sentinel.slots.block.degrade.DegradeRuleManager.loadRules([])
    }

    def cleanup() {
        FlowRuleManager.loadRules([])
        com.alibaba.csp.sentinel.slots.block.degrade.DegradeRuleManager.loadRules([])
    }

    private static List<FlowRule> blockAllRule(String resource) {
        def rule = new FlowRule()
        rule.resource = resource
        rule.grade = RuleConstant.FLOW_GRADE_QPS
        rule.count = 0
        rule.strategy = RuleConstant.STRATEGY_DIRECT
        rule.controlBehavior = RuleConstant.CONTROL_BEHAVIOR_DEFAULT
        return [rule]
    }

    def "normal execution without rules"() {
        given:
        def ctx = new SimpleContext(name: "sentinel-normal")
        def command = new SentinelCommand<SimpleContext, String>("hello", { c -> "hello_sentinel" })

        when:
        def runner = new SentinelJobBuilder<SimpleContext>()
                .addSentinelNode("sentinel", command)
                .run(ctx)

        then:
        runner.getResult("sentinel") == "hello_sentinel"
    }

    def "flow rule blocks execution and fallback returns default value"() {
        given:
        def ctx = new SimpleContext(name: "sentinel-block-fallback")
        FlowRuleManager.loadRules(blockAllRule("blocked"))
        def command = new SentinelCommand<SimpleContext, String>("blocked", { c -> "should_not_run" })
                .withFallback({ c, e ->
                    assert e instanceof com.alibaba.csp.sentinel.slots.block.BlockException
                    "fallback_value"
                })

        when:
        def runner = new SentinelJobBuilder<SimpleContext>()
                .addSentinelNode("blockedNode", command)
                .run(ctx)

        then:
        runner.getResult("blockedNode") == "fallback_value"
    }

    def "flow rule blocks execution without fallback"() {
        given:
        def ctx = new SimpleContext(name: "sentinel-block")
        FlowRuleManager.loadRules(blockAllRule("blocked-no-fallback"))
        def command = new SentinelCommand<SimpleContext, String>("blocked-no-fallback", { c -> "should_not_run" })

        when:
        new SentinelJobBuilder<SimpleContext>()
                .addSentinelNode("blockedNode", command)
                .run(ctx)

        then:
        thrown(ExecutionException)
    }

    def "Sentinel node with DAG dependencies"() {
        given:
        def ctx = new SimpleContext(name: "sentinel-dag")
        def upstream = new SentinelCommand<SimpleContext, String>("upstream", { c -> "upstream_result" })
        def downstream = new SentinelCommand<SimpleContext, String>("downstream", { c -> "downstream_result" })

        when:
        def runner = new SentinelJobBuilder<SimpleContext>()
                .addSentinelNode("upstream", upstream)
                .addSentinelNode("downstream", downstream).depend("upstream")
                .run(ctx)

        then:
        runner.getResult("upstream") == "upstream_result"
        runner.getResult("downstream") == "downstream_result"
    }

    def "multiple Sentinel nodes with independent resource rules"() {
        given:
        def ctx = new SimpleContext(name: "sentinel-multi")
        FlowRuleManager.loadRules(blockAllRule("blocked-a"))

        def a = new SentinelCommand<SimpleContext, String>("blocked-a", { c -> "a" })
                .withFallback({ c, e -> "a_fallback" })
        def b = new SentinelCommand<SimpleContext, String>("allowed-b", { c -> "b" })

        when:
        def runner = new SentinelJobBuilder<SimpleContext>()
                .addSentinelNode("nodeA", a)
                .addSentinelNode("nodeB", b).depend("nodeA")
                .run(ctx)

        then:
        runner.getResult("nodeA") == "a_fallback"
        runner.getResult("nodeB") == "b"
    }

    def "degrade fallback is invoked when command throws business exception"() {
        given:
        def ctx = new SimpleContext(name: "sentinel-degrade")
        def command = new SentinelCommand<SimpleContext, String>("unstable", { c -> throw new RuntimeException("boom") })
                .withFallback({ c, e -> "degraded" })

        when:
        def runner = new SentinelJobBuilder<SimpleContext>()
                .addSentinelNode("unstableNode", command)
                .run(ctx)

        then:
        runner.getResult("unstableNode") == "degraded"
    }
    def 'business exceptions are reported to the Sentinel circuit breaker'() {
        given:
        def calls = new java.util.concurrent.atomic.AtomicInteger()
        def resource = 'business-breaker-' + UUID.randomUUID()
        def rule = new com.alibaba.csp.sentinel.slots.block.degrade.DegradeRule(resource)
        rule.grade = RuleConstant.DEGRADE_GRADE_EXCEPTION_COUNT
        rule.count = 2
        rule.minRequestAmount = 2
        rule.timeWindow = 10
        rule.statIntervalMs = 10000
        com.alibaba.csp.sentinel.slots.block.degrade.DegradeRuleManager.loadRules([rule])
        def command = new SentinelCommand<SimpleContext, String>(resource, { c ->
            calls.incrementAndGet()
            throw new IllegalStateException('business failure')
        }).withFallback({ c, e -> 'fallback' })
        def builder = new SentinelJobBuilder<SimpleContext>().addSentinelNode('protected', command)
        when:
        10.times { builder.run(new SimpleContext()) }
        then:
        calls.get() < 10
        cleanup:
        builder.close()
    }

}
