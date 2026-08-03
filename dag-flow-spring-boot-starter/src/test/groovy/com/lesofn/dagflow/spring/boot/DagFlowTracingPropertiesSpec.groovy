package com.lesofn.dagflow.spring.boot

import com.lesofn.dagflow.spring.boot.autoconfigure.DagFlowAutoConfiguration
import com.lesofn.dagflow.spring.boot.autoconfigure.DagFlowProperties
import com.lesofn.dagflow.tracing.DagFlowTracing
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import spock.lang.Specification

/**
 * DagFlowProperties tracing 配置测试
 */
class DagFlowTracingPropertiesSpec extends Specification {

    def runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(DagFlowAutoConfiguration))

    void setup() {
        DagFlowTracing.setOpenTelemetry(null)
    }

    void cleanup() {
        DagFlowTracing.setOpenTelemetry(null)
    }

    // tracingEnabled 默认为 true
    def "tracingEnabled defaults to true"() {
        expect:
        runner.run { context ->
            def props = context.getBean(DagFlowProperties)
            assert props.isTracingEnabled()
            assert !DagFlowTracing.isTracingDisabled()
        }
    }

    // tracingEnabled 可配置为 false，并应把 DagFlowTracing 设置为 no-op
    def "tracingEnabled set to false disables tracing"() {
        expect:
        runner.withPropertyValues("dagflow.tracing-enabled=false").run { context ->
            def props = context.getBean(DagFlowProperties)
            assert !props.isTracingEnabled()
            assert DagFlowTracing.isTracingDisabled()
        }
    }
}
