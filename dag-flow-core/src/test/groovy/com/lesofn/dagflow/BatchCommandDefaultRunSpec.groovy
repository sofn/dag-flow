package com.lesofn.dagflow

import com.lesofn.dagflow.api.BatchCommand
import com.lesofn.dagflow.api.context.DagFlowContext
import com.lesofn.dagflow.exception.DagFlowRunException
import spock.lang.Specification

class BatchCommandDefaultRunSpec extends Specification {

    static class EmptyContext extends DagFlowContext {}

    def "BatchCommand#run(context) must not be called directly"() {
        given:
        def command = new BatchCommand<EmptyContext, Long, String>() {
            @Override
            Set<Long> batchParam(EmptyContext context) {
                return [1L]
            }

            @Override
            String run(EmptyContext context, Long param) {
                return "ok"
            }
        }

        when:
        command.run(new EmptyContext())

        then:
        def e = thrown(DagFlowRunException)
        e.message.contains("must not call run(context)")
    }
}
