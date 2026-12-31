package com.lesofn.dagflow.tracing;

import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Context;
import lombok.extern.slf4j.Slf4j;

/**
 * dag-flow OpenTelemetry 链路追踪工具类
 * <p>
 * 当 OpenTelemetry SDK 未配置时，所有操作均为 no-op，无性能开销。
 * <p>
 * 可通过 {@link #setOpenTelemetry(OpenTelemetry)} 设置自定义实例，
 * 未设置时回退到 {@link GlobalOpenTelemetry}。
 *
 * @author sofn
 */
@Slf4j
public final class DagFlowTracing {

    public static final String INSTRUMENTATION_NAME = "dag-flow";

    // ======================== Attribute Keys ========================

    public static final AttributeKey<Long> ATTR_NODE_COUNT = AttributeKey.longKey("dagflow.node.count");
    public static final AttributeKey<String> ATTR_NODE_NAME = AttributeKey.stringKey("dagflow.node.name");
    public static final AttributeKey<String> ATTR_NODE_TYPE = AttributeKey.stringKey("dagflow.node.type");
    public static final AttributeKey<Long> ATTR_BATCH_SIZE = AttributeKey.longKey("dagflow.batch.size");
    public static final AttributeKey<String> ATTR_BATCH_PARAM = AttributeKey.stringKey("dagflow.batch.param");
    public static final AttributeKey<Long> ATTR_RETRY_COUNT = AttributeKey.longKey("dagflow.retry.count");
    public static final AttributeKey<Long> ATTR_ATTEMPT_COUNT = AttributeKey.longKey("dagflow.attempt.count");
    public static final AttributeKey<Boolean> ATTR_DEGRADED = AttributeKey.booleanKey("dagflow.degraded");
    public static final AttributeKey<Long> ATTR_ATTEMPT = AttributeKey.longKey("dagflow.attempt");
    public static final AttributeKey<Long> ATTR_BATCH_FAILED = AttributeKey.longKey("dagflow.batch.failed");

    private static volatile OpenTelemetry openTelemetry;

    private DagFlowTracing() {
    }

    /**
     * 设置自定义 OpenTelemetry 实例（优先于 GlobalOpenTelemetry）。
     * 传入 null 则恢复使用 GlobalOpenTelemetry。
     */
    public static void setOpenTelemetry(OpenTelemetry otel) {
        openTelemetry = otel;
    }

    public static Tracer tracer() {
        OpenTelemetry otel = openTelemetry;
        if (otel != null) {
            return otel.getTracer(INSTRUMENTATION_NAME);
        }
        return GlobalOpenTelemetry.getTracer(INSTRUMENTATION_NAME);
    }

    /**
     * 返回是否显式将当前 Tracing 设置为 no-op（例如通过 Spring Boot 的 dagflow.tracing-enabled=false）。
     */
    public static boolean isTracingDisabled() {
        return openTelemetry != null && openTelemetry == OpenTelemetry.noop();
    }

    /**
     * 创建 DAG 执行根 Span
     */
    public static Span startDagSpan(int nodeCount) {
        return tracer().spanBuilder("dagflow.run")
                .setSpanKind(SpanKind.INTERNAL)
                .setAttribute(ATTR_NODE_COUNT, (long) nodeCount)
                .startSpan();
    }

    /**
     * 创建节点执行 Span（作为 parentContext 的子 Span）
     */
    public static Span startNodeSpan(Context parentContext, String nodeName, String nodeType) {
        return tracer().spanBuilder("dagflow.node." + nodeName)
                .setParent(parentContext)
                .setSpanKind(SpanKind.INTERNAL)
                .setAttribute(ATTR_NODE_NAME, nodeName)
                .setAttribute(ATTR_NODE_TYPE, nodeType)
                .startSpan();
    }

    /**
     * 创建批量子项 Span
     */
    public static Span startBatchItemSpan(Context parentContext, String nodeName, Object param) {
        return tracer().spanBuilder("dagflow.batch." + nodeName)
                .setParent(parentContext)
                .setSpanKind(SpanKind.INTERNAL)
                .setAttribute(ATTR_NODE_NAME, nodeName)
                .startSpan();
    }

    /** Record a retry event on the node span. */
    public static void recordRetry(Span span, long upcomingAttempt) {
        if (span != null) {
            span.setAttribute(ATTR_ATTEMPT, upcomingAttempt);
            span.addEvent("dagflow.retry");
        }
    }

    /** Record a fallback (degradation) event on the node span. */
    public static void recordFallback(Span span, Throwable cause) {
        if (span != null) {
            span.setAttribute(ATTR_DEGRADED, true);
            span.addEvent("dagflow.fallback");
            if (cause != null) span.recordException(cause);
        }
    }

    /** Populate final attempt/retry/degradation summary attributes on the node span. */
    public static void markSummary(Span span, long attemptCount, long retryCount, boolean degraded) {
        if (span != null) {
            span.setAttribute(ATTR_ATTEMPT_COUNT, attemptCount);
            span.setAttribute(ATTR_RETRY_COUNT, retryCount);
            if (degraded) span.setAttribute(ATTR_DEGRADED, true);
        }
    }

    /**
     * 成功结束 Span
     */
    public static void endSpanOk(Span span) {
        if (span != null) {
            try {
                span.setStatus(StatusCode.OK);
                span.end();
            } catch (RuntimeException failure) {
                log.warn("DagFlow span completion failed", failure);
            }
        }
    }

    /**
     * 异常结束 Span
     */
    public static void endSpanError(Span span, Throwable error) {
        if (span != null) {
            try {
                span.setStatus(StatusCode.ERROR, error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage());
                span.recordException(error);
                span.end();
            } catch (RuntimeException failure) {
                log.warn("DagFlow span completion failed", failure);
            }
        }
    }
}
