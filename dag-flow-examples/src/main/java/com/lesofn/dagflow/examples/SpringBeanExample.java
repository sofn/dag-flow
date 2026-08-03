package com.lesofn.dagflow.examples;

import com.lesofn.dagflow.JobBuilder;
import com.lesofn.dagflow.JobRunner;
import com.lesofn.dagflow.api.AsyncCommand;
import com.lesofn.dagflow.api.SyncCommand;
import com.lesofn.dagflow.api.context.DagFlowContext;
import com.lesofn.dagflow.spring.SpringContextHolder;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Spring Bean 依赖示例
 * <p>
 * 手动启动一个 Spring 应用上下文，将 {@link SpringContextHolder} 注册为 bean，
 * 然后在 DAG 节点中通过 {@link JobBuilder#dependSpringBean(String...)} 依赖 Spring Bean。
 */
public class SpringBeanExample {

    public static class SpringContext extends DagFlowContext {
        private final Long userId;

        public SpringContext(Long userId) {
            this.userId = userId;
        }
    }

    public static class UserProfileCommand implements AsyncCommand<SpringContext, String> {
        @Override
        public String run(SpringContext context) throws Exception {
            Thread.sleep(15);
            return "profile-" + context.userId;
        }
    }

    public static class UserService implements SyncCommand<SpringContext, String> {
        @Override
        public String run(SpringContext context) throws Exception {
            return "spring-user-" + context.userId;
        }
    }

    public static class GreetingCommand implements SyncCommand<SpringContext, String> {
        @Override
        public String run(SpringContext context) throws Exception {
            String profile = context.getResult(UserProfileCommand.class);
            String user = context.getResult("userService");
            return "greeting [" + user + ", " + profile + "]";
        }
    }

    @Configuration
    public static class SpringConfig {
        @Bean
        public SpringContextHolder springContextHolder() {
            return new SpringContextHolder();
        }

        @Bean
        public UserService userService() {
            return new UserService();
        }
    }

    public static void main(String[] args) throws Exception {
        AnnotationConfigApplicationContext appContext = new AnnotationConfigApplicationContext(SpringConfig.class);
        try {
            try (JobBuilder<SpringContext> builder = new JobBuilder<>()) {
                JobRunner<SpringContext> runner = builder
                        .node(UserProfileCommand.class)
                        .node(GreetingCommand.class).depend(UserProfileCommand.class).dependSpringBean("userService")
                        .run(new SpringContext(42L));

                System.out.println("[Spring] " + runner.getResult(GreetingCommand.class));
            }
        } finally {
            appContext.close();
        }
    }
}
