package com.lesofn.dagflow.spring.boot.autoconfigure;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * dag-flow 配置属性
 *
 * @author sofn
 */
@ConfigurationProperties(prefix = "dagflow")
public class DagFlowProperties {

    /**
     * 是否启用 dag-flow 自动配置
     */
    private boolean enabled = true;

    /**
     * 是否启用 OpenTelemetry 链路追踪（需要 classpath 包含 opentelemetry-api）
     */
    private boolean tracingEnabled = true;

    /**
     * 是否启用 replay 执行记录和 Web 端点
     */
    private boolean replayEnabled = false;

    /**
     * replay 记录缓存条数上限
     */
    private int replayCacheSize = 100;

    private boolean replayAutoSave = true;
    private boolean contextPropagationEnabled;
    private final Executor executor = new Executor();

    public boolean isReplayAutoSave() { return replayAutoSave; }
    public void setReplayAutoSave(boolean value) { replayAutoSave = value; }
    public boolean isContextPropagationEnabled() { return contextPropagationEnabled; }
    public void setContextPropagationEnabled(boolean value) { contextPropagationEnabled = value; }
    public Executor getExecutor() { return executor; }

    public static class Executor {
        private boolean virtualThreads;
        private int asyncThreads = Runtime.getRuntime().availableProcessors() * 8;
        private int calcThreads = Runtime.getRuntime().availableProcessors() + 1;
        private int syncThreads = Math.max(2, Runtime.getRuntime().availableProcessors());
        private int queueCapacity;

        public boolean isVirtualThreads() { return virtualThreads; }
        public void setVirtualThreads(boolean value) { virtualThreads = value; }
        public int getAsyncThreads() { return asyncThreads; }
        public void setAsyncThreads(int value) { asyncThreads = positive(value); }
        public int getCalcThreads() { return calcThreads; }
        public void setCalcThreads(int value) { calcThreads = positive(value); }
        public int getSyncThreads() { return syncThreads; }
        public void setSyncThreads(int value) { syncThreads = positive(value); }
        public int getQueueCapacity() { return queueCapacity; }
        public void setQueueCapacity(int value) {
            if (value < 0) throw new IllegalArgumentException("queueCapacity must be nonnegative");
            queueCapacity = value;
        }
        private static int positive(int value) {
            if (value < 1) throw new IllegalArgumentException("thread count must be positive");
            return value;
        }
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public boolean isTracingEnabled() {
        return tracingEnabled;
    }

    public void setTracingEnabled(boolean tracingEnabled) {
        this.tracingEnabled = tracingEnabled;
    }

    public boolean isReplayEnabled() {
        return replayEnabled;
    }

    public void setReplayEnabled(boolean replayEnabled) {
        this.replayEnabled = replayEnabled;
    }

    public int getReplayCacheSize() {
        return replayCacheSize;
    }

    public void setReplayCacheSize(int replayCacheSize) {
        this.replayCacheSize = replayCacheSize;
    }
}
