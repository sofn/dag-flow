package com.lesofn.dagflow.spring.boot.autoconfigure;

import com.lesofn.dagflow.JobBuilder;
import com.lesofn.dagflow.context.ContextPropagator;
import com.lesofn.dagflow.executor.DagFlowExecutor;
import com.lesofn.dagflow.executor.DagFlowExecutorConfig;
import com.lesofn.dagflow.listener.DagFlowListener;
import com.lesofn.dagflow.replay.DagFlowReplaySink;
import com.lesofn.dagflow.spring.boot.DagFlowJobBuilderFactory;
import com.lesofn.dagflow.spring.SpringContextHolder;
import com.lesofn.dagflow.spring.boot.replay.DagFlowReplayController;
import com.lesofn.dagflow.spring.boot.replay.DagFlowReplayStore;
import com.lesofn.dagflow.tracing.DagFlowTracing;
import io.opentelemetry.api.OpenTelemetry;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/**
 * dag-flow Spring Boot 自动配置
 * <p>
 * 安装后自动注册 {@link SpringContextHolder}，使 {@link JobBuilder#dependSpringBean(String...)} 开箱即用。
 *
 * @author sofn
 */
@AutoConfiguration
@ConditionalOnClass(JobBuilder.class)
@EnableConfigurationProperties(DagFlowProperties.class)
@ConditionalOnProperty(prefix = "dagflow", name = "enabled", havingValue = "true", matchIfMissing = true)
public class DagFlowAutoConfiguration implements InitializingBean {

    private final DagFlowProperties properties;

    public DagFlowAutoConfiguration(DagFlowProperties properties) {
        this.properties = properties;
    }

    @Bean
    @ConditionalOnMissingBean
    public SpringContextHolder springContextHolder() {
        return new SpringContextHolder();
    }

    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean
    public DagFlowExecutor dagFlowExecutor(DagFlowProperties properties) {
        DagFlowProperties.Executor config = properties.getExecutor();
        if (config.isVirtualThreads()) return DagFlowExecutor.virtualThreads();
        return DagFlowExecutor.owned(new DagFlowExecutorConfig()
                .asyncExecutor(pool(config.getAsyncThreads(), config.getQueueCapacity(), "dagflow_spring_async-"))
                .calcExecutor(pool(config.getCalcThreads(), config.getQueueCapacity(), "dagflow_spring_calc-"))
                .syncExecutor(pool(config.getSyncThreads(), config.getQueueCapacity(), "dagflow_spring_sync-")));
    }

    private static java.util.concurrent.ExecutorService pool(int size, int capacity, String name) {
        java.util.concurrent.BlockingQueue<Runnable> queue = capacity == 0 ? new java.util.concurrent.LinkedBlockingQueue<>()
                : new java.util.concurrent.ArrayBlockingQueue<>(capacity);
        java.util.concurrent.ThreadPoolExecutor pool = new java.util.concurrent.ThreadPoolExecutor(size, size, 60,
                java.util.concurrent.TimeUnit.SECONDS, queue, Thread.ofPlatform().daemon(true).name(name, 0).factory(),
                new java.util.concurrent.ThreadPoolExecutor.AbortPolicy());
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "dagflow", name = "context-propagation-enabled", havingValue = "true")
    public ContextPropagator dagFlowContextPropagator() { return ContextPropagator.mdc(); }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "dagflow", name = "replay-enabled", havingValue = "true")
    public DagFlowReplaySink dagFlowReplaySink(DagFlowReplayStore store, DagFlowProperties properties) {
        return properties.isReplayAutoSave() ? store::put : replay -> {};
    }

    @Bean
    @ConditionalOnMissingBean
    public DagFlowJobBuilderFactory dagFlowJobBuilderFactory(DagFlowExecutor executor,
            ObjectProvider<DagFlowListener> listeners, ObjectProvider<ContextPropagator> propagator,
            ObjectProvider<DagFlowReplaySink> sink, DagFlowProperties properties) {
        return new DagFlowJobBuilderFactory(executor, listeners.orderedStream().toList(),
                propagator.getIfAvailable(), sink.getIfAvailable(), properties.isReplayEnabled());
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "dagflow", name = "replay-enabled", havingValue = "true", matchIfMissing = false)
    public DagFlowReplayStore dagFlowReplayStore(DagFlowProperties properties) {
        return new DagFlowReplayStore(properties.getReplayCacheSize());
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "dagflow", name = "replay-enabled", havingValue = "true", matchIfMissing = false)
    @ConditionalOnWebApplication
    public DagFlowReplayController dagFlowReplayController(DagFlowReplayStore store) {
        return new DagFlowReplayController(store);
    }

    @Override
    public void afterPropertiesSet() {
        if (!properties.isTracingEnabled()) {
            DagFlowTracing.setOpenTelemetry(OpenTelemetry.noop());
        } else if (DagFlowTracing.isTracingDisabled()) {
            // 从 no-op 恢复，使用 GlobalOpenTelemetry 或用户自定义的 OpenTelemetry
            DagFlowTracing.setOpenTelemetry(null);
        }
    }
}
