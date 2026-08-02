package com.lesofn.dagflow

import com.lesofn.dagflow.spring.SpringContextHolder
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.support.PropertySourcesPlaceholderConfigurer
import org.springframework.core.env.MutablePropertySources
import org.springframework.core.env.PropertySource
import spock.lang.Specification

class SpringContextHolderSpec extends Specification {

    def cleanup() {
        new SpringContextHolder().destroy()
    }

    def "isInjectedApplicationContext returns false when not set"() {
        expect:
        !SpringContextHolder.isInjectedApplicationContext()
    }

    def "getApplicationContext throws when not injected"() {
        when:
        SpringContextHolder.getApplicationContext()

        then:
        thrown(IllegalStateException)
    }

    def "getBean throws when not injected"() {
        when:
        SpringContextHolder.getBean(Object)

        then:
        thrown(IllegalStateException)
    }

    def "getBeansOfType throws when not injected"() {
        when:
        SpringContextHolder.getBeansOfType(Object)

        then:
        thrown(IllegalStateException)
    }

    def "getBean by name throws when not injected"() {
        when:
        SpringContextHolder.getBean("foo")

        then:
        thrown(IllegalStateException)
    }

    def "getProperty returns null when not injected"() {
        expect:
        SpringContextHolder.getProperty("missing") == null
    }

    def "getProperty returns default value when not injected"() {
        expect:
        SpringContextHolder.getProperty("missing", String, "default") == "default"
    }

    def "setApplicationContext and getApplicationContext round-trip"() {
        given:
        def context = new AnnotationConfigApplicationContext()
        context.refresh()
        def holder = new SpringContextHolder()

        when:
        holder.setApplicationContext(context)

        then:
        SpringContextHolder.isInjectedApplicationContext()
        SpringContextHolder.getApplicationContext().is(context)

        cleanup:
        holder.destroy()
        context.close()
    }

    def "getBean and getBeansOfType delegate to injected context"() {
        given:
        def context = new AnnotationConfigApplicationContext()
        context.register(BeanConfig)
        context.refresh()
        def holder = new SpringContextHolder()
        holder.setApplicationContext(context)

        expect:
        SpringContextHolder.getBean("valueBean") == "hello"
        SpringContextHolder.getBean(String) == "hello"
        SpringContextHolder.getBeansOfType(String).size() == 1

        cleanup:
        holder.destroy()
        context.close()
    }

    def "getProperty reads from environment"() {
        given:
        def context = new AnnotationConfigApplicationContext()
        context.getEnvironment().getPropertySources().addLast(new PropertySource.StubPropertySource("test") {
            @Override
            String getProperty(String name) {
                return name == "app.name" ? "dag-flow" : null
            }
        })
        context.refresh()
        def holder = new SpringContextHolder()
        holder.setApplicationContext(context)

        expect:
        SpringContextHolder.getProperty("app.name") == "dag-flow"
        SpringContextHolder.getProperty("app.missing", String, "default") == "default"

        cleanup:
        holder.destroy()
        context.close()
    }

    def "getProperty falls back to PropertySourcesPlaceholderConfigurer"() {
        given:
        def context = new AnnotationConfigApplicationContext()
        def configurer = new PropertySourcesPlaceholderConfigurer()
        def sources = new MutablePropertySources()
        sources.addLast(new PropertySource.StubPropertySource("localProperties") {
            @Override
            String getProperty(String name) {
                return name == "fallback.key" ? "fallbackValue" : null
            }
        })
        configurer.setPropertySources(sources)
        context.getBeanFactory().registerSingleton("propertySourcesPlaceholderConfigurer", configurer)
        context.refresh()

        def holder = new SpringContextHolder()
        holder.setApplicationContext(context)

        expect:
        SpringContextHolder.getProperty("fallback.key") == "fallbackValue"

        cleanup:
        holder.destroy()
        context.close()
    }

    @Configuration
    static class BeanConfig {
        @Bean
        String valueBean() {
            return "hello"
        }
    }
}
