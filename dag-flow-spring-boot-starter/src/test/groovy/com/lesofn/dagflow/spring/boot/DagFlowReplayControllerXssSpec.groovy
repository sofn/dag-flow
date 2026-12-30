package com.lesofn.dagflow.spring.boot

import com.lesofn.dagflow.replay.DagFlowReplay
import com.lesofn.dagflow.replay.NodeReplayRecord
import com.lesofn.dagflow.spring.boot.replay.DagFlowReplayController
import com.lesofn.dagflow.spring.boot.replay.DagFlowReplayStore
import spock.lang.Specification

import java.time.Instant

/**
 * XSS regression tests for {@link DagFlowReplayController}.
 * Ensures all user-controllable strings rendered as HTML are escaped.
 */
class DagFlowReplayControllerXssSpec extends Specification {

    private static final String PAYLOAD = "<script>alert('XSS')</script>"

    private DagFlowReplay createMaliciousReplay(String id) {
        return new DagFlowReplay(
                id,
                Instant.now(),
                Instant.now(),
                100L,
                1,
                false,
                [new NodeReplayRecord(
                        PAYLOAD,
                        PAYLOAD,
                        PAYLOAD,
                        [PAYLOAD],
                        0, 50, 0, 50,
                        false,
                        PAYLOAD
                )]
        )
    }

    def "list endpoint escapes replay id in HTML and href"() {
        given:
        def store = new DagFlowReplayStore(10)
        store.put(createMaliciousReplay("id-" + PAYLOAD))
        def controller = new DagFlowReplayController(store)

        when:
        def html = controller.list()

        then:
        !html.contains(PAYLOAD)
        html.contains("&lt;script&gt;alert(&#39;XSS&#39;)&lt;/script&gt;")
    }

    def "detail endpoint escapes node name, type, thread, dependencies and error message"() {
        given:
        def store = new DagFlowReplayStore(10)
        def replay = createMaliciousReplay("detail-xss")
        store.put(replay)
        def controller = new DagFlowReplayController(store)

        when:
        def response = controller.detail("detail-xss")
        def html = response.body

        then:
        response.statusCode.is2xxSuccessful()
        !html.contains(PAYLOAD)
        html.contains("&lt;script&gt;alert(&#39;XSS&#39;)&lt;/script&gt;")
    }

    def "detail endpoint returns 404 for unknown id"() {
        given:
        def store = new DagFlowReplayStore(10)
        def controller = new DagFlowReplayController(store)

        expect:
        controller.detail("missing").statusCode.is4xxClientError()
    }
    def 'replay links include the servlet context path'() {
        given:
        def store = new DagFlowReplayStore(10)
        store.put(createMaliciousReplay('context-path'))
        def controller = new DagFlowReplayController(store)
        def request = new org.springframework.mock.web.MockHttpServletRequest()
        request.contextPath = '/application'
        org.springframework.web.context.request.RequestContextHolder.setRequestAttributes(
                new org.springframework.web.context.request.ServletRequestAttributes(request))
        expect:
        controller.list().contains("href='/application/dagflow/replay/context-path'")
        controller.detail('context-path').body.contains("href='/application/dagflow/replay'")
        cleanup:
        org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes()
    }

}
