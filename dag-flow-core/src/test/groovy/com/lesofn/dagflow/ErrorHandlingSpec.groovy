package com.lesofn.dagflow

import com.lesofn.dagflow.error.DagFlowErrorHandler
import com.lesofn.dagflow.error.ErrorDecision
import com.lesofn.dagflow.test1.Test1Context
import com.lesofn.dagflow.testerror.Job1 as ErrorTestJob1
import com.lesofn.dagflow.testerror.JobError1
import spock.lang.Specification

import java.util.concurrent.ExecutionException

/**
 * 错误处理测试（迁移自 testerror/TestStarter）
 */
class ErrorHandlingSpec extends Specification {

    // 依赖节点抛出异常时，执行抛出 ExecutionException
    // JobError1(throws) → Job1
    def "dependency node exception throws ExecutionException"() {
        given:
        def request = new Test1Context()
        request.setName("hello")
        def builder = new JobBuilder<Test1Context>()
        builder.node(ErrorTestJob1.class).depend(JobError1.class)

        when:
        builder.run(request)

        then:
        thrown(ExecutionException)
    }

    // 节点自身抛出异常时，执行抛出 ExecutionException
    // JobError1(throws)
    def "node self exception throws ExecutionException"() {
        given:
        def request = new Test1Context()
        request.setName("hello")
        def builder = new JobBuilder<Test1Context>()
        builder.node(JobError1.class)

        when:
        builder.run(request)

        then:
        thrown(ExecutionException)
    }

    // DAG 级 error handler 返回 RETHROW 时仍抛出 ExecutionException
    def "DAG error handler with RETHROW still throws"() {
        given:
        def request = new Test1Context()
        request.setName("hello")
        def builder = new JobBuilder<Test1Context>()
        builder.node(JobError1.class)
        builder.onError({ ctx, error -> ErrorDecision.RETHROW } as DagFlowErrorHandler<Test1Context>)

        when:
        builder.run(request)

        then:
        thrown(ExecutionException)
    }

    // DAG 级 error handler 返回 IGNORE 时不抛出异常，runner 仍可返回
    def "DAG error handler with IGNORE suppresses exception"() {
        given:
        def request = new Test1Context()
        request.setName("hello")
        def builder = new JobBuilder<Test1Context>()
        builder.node(ErrorTestJob1.class).depend(JobError1.class)
        builder.onError({ ctx, error -> ErrorDecision.IGNORE } as DagFlowErrorHandler<Test1Context>)

        when:
        def runner = builder.run(request)

        then:
        noExceptionThrown()
        runner != null
    }

    // DAG 级 error handler 可以接收到真实的异常原因
    def "DAG error handler receives root cause"() {
        given:
        def request = new Test1Context()
        request.setName("hello")
        Throwable captured = null
        def builder = new JobBuilder<Test1Context>()
        builder.node(JobError1.class)
        builder.onError({ ctx, error ->
            captured = error
            ErrorDecision.RETHROW
        } as DagFlowErrorHandler<Test1Context>)

        when:
        builder.run(request)

        then:
        thrown(ExecutionException)
        captured != null
        captured.message.contains("Something went wrong")
    }
}
