package com.lesofn.dagflow

import com.lesofn.dagflow.api.AsyncCommand
import com.lesofn.dagflow.api.context.DagFlowContext
import com.lesofn.dagflow.spring.SpringContextHolder
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import spock.lang.Specification

class SpringBeanDagSpec extends Specification {

    static class SpringContext extends DagFlowContext {}

    static class SpringBeanJob implements AsyncCommand<SpringContext, String> {
        @Override
        String run(SpringContext context) {
            return "spring-result"
        }
    }

    static class DependOnSpringBean implements AsyncCommand<SpringContext, String> {
        @Override
        String run(SpringContext context) {
            return context.getResult("springBean")
        }

        @Override
        String dependNodeName() {
            return "springBean"
        }
    }

    def cleanup() {
        new SpringContextHolder().destroy()
    }

    def "JobBuilder can depend on a Spring bean by name"() {
        given:
        def appContext = new AnnotationConfigApplicationContext()
        appContext.getBeanFactory().registerSingleton("springBean", new SpringBeanJob())
        appContext.refresh()
        def holder = new SpringContextHolder()
        holder.setApplicationContext(appContext)

        when:
        def runner = new JobBuilder<SpringContext>()
                .node(DependOnSpringBean.class)
                .run(new SpringContext())

        then:
        runner.getResult(DependOnSpringBean.class) == "spring-result"

        cleanup:
        holder.destroy()
        appContext.close()
    }

    def "JobBuilder dependSpringBean resolves bean and executes downstream"() {
        given:
        def appContext = new AnnotationConfigApplicationContext()
        appContext.getBeanFactory().registerSingleton("springBean", new SpringBeanJob())
        appContext.refresh()
        def holder = new SpringContextHolder()
        holder.setApplicationContext(appContext)

        when:
        def runner = new JobBuilder<SpringContext>()
                .node("downstream", { ctx -> "down:" + ctx.getResult("springBean") } as java.util.function.Function)
                .dependSpringBean("springBean")
                .run(new SpringContext())

        then:
        runner.getResult("downstream") == "down:spring-result"

        cleanup:
        holder.destroy()
        appContext.close()
    }
}
