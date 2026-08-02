package com.lesofn.dagflow.spring.boot

import com.lesofn.dagflow.spring.boot.autoconfigure.DagFlowProperties
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import spock.lang.Specification

class DagFlowPropertiesBindingSpec extends Specification {

    def runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(com.lesofn.dagflow.spring.boot.autoconfigure.DagFlowAutoConfiguration))

    def "DagFlowProperties setters update values"() {
        given:
        def props = new DagFlowProperties()

        when:
        props.setEnabled(false)
        props.setTracingEnabled(false)

        then:
        !props.isEnabled()
        !props.isTracingEnabled()
    }

    def "DagFlowProperties tracingEnabled can be bound via property"() {
        expect:
        runner.withPropertyValues("dagflow.tracing-enabled=false").run { context ->
            def props = context.getBean(DagFlowProperties)
            assert !props.isTracingEnabled()
        }
    }
}
