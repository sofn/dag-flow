package com.lesofn.dagflow.examples;

import com.lesofn.dagflow.JobBuilder;
import com.lesofn.dagflow.JobRunner;
import com.lesofn.dagflow.api.SyncCommand;
import com.lesofn.dagflow.api.context.DagFlowContext;
import com.lesofn.dagflow.spring.boot.autoconfigure.DagFlowAutoConfiguration;
import com.lesofn.dagflow.spring.boot.replay.DagFlowReplayController;
import com.lesofn.dagflow.spring.boot.replay.DagFlowReplayStore;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Spring Boot Starter 示例：自动配置 + replay 端点
 * <p>
 * 验证开启 {@code dagflow.replay-enabled=true} 后，会创建 {@link DagFlowReplayController}；
 * 执行一次带 replay 的 DAG，把记录存入 {@link DagFlowReplayStore}，然后通过 controller API 读取。
 */
class SpringBootReplayExampleTest {

    static class DemoContext extends DagFlowContext {
        private final String name;

        DemoContext(String name) {
            this.name = name;
        }
    }

    public static class UserService implements SyncCommand<DemoContext, String> {
        @Override
        public String run(DemoContext context) throws Exception {
            return "hello " + context.name;
        }
    }

    public static class GreetCommand implements SyncCommand<DemoContext, String> {
        @Override
        public String run(DemoContext context) throws Exception {
            String user = context.getResult("userService");
            return user + " from dag-flow";
        }
    }

    @Configuration
    static class DemoConfig {
        @Bean
        public UserService userService() {
            return new UserService();
        }
    }

    @Test
    void replayControllerExposesExecutionRecord() {
        new WebApplicationContextRunner()
                .withUserConfiguration(DemoConfig.class)
                .withPropertyValues("dagflow.replay-enabled=true")
                .withConfiguration(org.springframework.boot.autoconfigure.AutoConfigurations.of(DagFlowAutoConfiguration.class))
                .run(context -> {
                    DagFlowReplayStore store = context.getBean(DagFlowReplayStore.class);
                    DagFlowReplayController controller = context.getBean(DagFlowReplayController.class);

                    JobRunner<DemoContext> runner = new JobBuilder<DemoContext>()
                            .enableReplay()
                            .node(GreetCommand.class)
                            .dependSpringBean("userService")
                            .run(new DemoContext("spring"));

                    assertThat(runner.getResult(GreetCommand.class)).isEqualTo("hello spring from dag-flow");

                    store.put(runner.getReplayRecord());

                    assertThat(controller.apiList()).hasSize(1);
                    assertThat(controller.apiList().get(0).success()).isTrue();
                });
    }
}
