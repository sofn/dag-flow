package com.lesofn.dagflow

import com.lesofn.dagflow.executor.DagFlowDefaultExecutor
import com.lesofn.dagflow.executor.DagFlowExecutor
import com.lesofn.dagflow.executor.DagFlowExecutorConfig
import spock.lang.Specification

import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class ExecutorSpec extends Specification {

    def "default executor provides async, calc and sync executors"() {
        when:
        def executor = DagFlowExecutor.defaultExecutor()

        then:
        executor.asyncExecutor() != null
        executor.calcExecutor() != null
        executor.syncExecutor() != null

        cleanup:
        executor?.close()
    }

    def "virtual threads executor provides executors"() {
        when:
        def executor = DagFlowExecutor.virtualThreads()

        then:
        executor.asyncExecutor() != null
        executor.calcExecutor() != null
        executor.syncExecutor() != null

        cleanup:
        executor?.close()
    }

    def "custom executor uses provided executors and does not close caller-provided ones"() {
        given:
        def async = Executors.newSingleThreadExecutor()
        def calc = Executors.newSingleThreadExecutor()
        def sync = Executors.newSingleThreadExecutor()

        when:
        def executor = DagFlowExecutor.custom(
                new DagFlowExecutorConfig()
                        .asyncExecutor(async)
                        .calcExecutor(calc)
                        .syncExecutor(sync)
        )

        then:
        executor.asyncExecutor().is(async)
        executor.calcExecutor().is(calc)
        executor.syncExecutor().is(sync)

        when:
        executor.close()

        then:
        !async.isShutdown()
        !calc.isShutdown()
        !sync.isShutdown()

        cleanup:
        async?.shutdownNow()
        calc?.shutdownNow()
        sync?.shutdownNow()
    }

    def "custom executor fills missing executors with defaults"() {
        given:
        def async = Executors.newSingleThreadExecutor()

        when:
        def executor = DagFlowExecutor.custom(
                new DagFlowExecutorConfig().asyncExecutor(async)
        )

        then:
        executor.asyncExecutor().is(async)
        executor.calcExecutor() != null
        executor.syncExecutor() != null

        cleanup:
        executor?.close()
        async?.shutdownNow()
    }

    def "close is idempotent"() {
        given:
        def executor = DagFlowExecutor.defaultExecutor()

        when:
        executor.close()
        executor.close()

        then:
        executor.asyncExecutor().isShutdown()
        executor.calcExecutor().isShutdown()
        executor.syncExecutor().isShutdown()
    }

    def "legacy default executor exposes non-null static executors"() {
        expect:
        DagFlowDefaultExecutor.ASYNC_DEFAULT_EXECUTOR != null
        DagFlowDefaultExecutor.CALC_DEFAULT_EXECUTOR != null
    }

    def "legacy default executor can create virtual thread executor"() {
        given:
        ExecutorService executor = DagFlowDefaultExecutor.newVirtualThreadExecutor()

        expect:
        executor != null

        cleanup:
        executor?.shutdownNow()
    }
}
