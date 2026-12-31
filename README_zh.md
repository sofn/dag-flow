<div align="center">

# dag-flow

**基于 DAG 的 Java 并行计算框架**

声明任务依赖关系，框架自动最大化并行度，简化多线程任务编排开发。

[![Java](https://img.shields.io/badge/Java-21%2B-blue?logo=openjdk)](https://openjdk.org/)
[![Gradle](https://img.shields.io/badge/Gradle-9.5.1-02303A?logo=gradle)](https://gradle.org/)
[![License](https://img.shields.io/badge/License-Apache%202.0-green)](LICENSE)

[**English**](README.md) | [**中文**](README_zh.md)

</div>

---

## 特性

- **基于 DAG 的并行执行** — 基于 `CompletableFuture`，根据声明的依赖关系自动最大化并行度
- **多种命令类型** — `SyncCommand`（独立 Sync 线程池）、`AsyncCommand`（I/O 线程池）、`CalcCommand`（CPU 线程池）、`BatchCommand`（扇出，支持 ALL/ANY/AT_LEAST_N 策略）
- **环路检测** — 执行前基于 DFS 的环路检测，清晰的错误报告
- **流式构建 API** — 链式调用 `.node().depend()`；Builder 可跨多次运行复用
- **自动命名** — `node(Class)` 自动生成名称（`fetchOrder#0`、`fetchOrder#1`、...）；`node(Function)` 使用 `node#0`、`node#1`、...
- **Lambda 支持** — `node()` 接受 `Function<C, R>` 或 `Consumer<C>`，轻量级节点无需建类
- **可扩展架构** — `JobBuilder` 支持继承扩展，方便接入第三方容错框架
- **Resilience4j 集成** — `dag-flow-resilience4j` 模块提供熔断器、重试、隔离仓、限流器、超时控制等能力
- **Alibaba Sentinel 集成** — `dag-flow-sentinel` 模块基于 Sentinel `SphU.entry()` 提供流控、降级和容错回退能力
- **Spring Cloud Circuit Breaker 集成** — `dag-flow-spring-cloud-circuitbreaker` 模块包装 Spring Cloud `CircuitBreaker` 抽象
- **Spring Boot Starter** — `dag-flow-spring-boot-starter` 自动配置 dag-flow 引擎，`dependSpringBean()` 开箱即用
- **虚拟线程** — `useVirtualThreads()` 启用 Java 21 虚拟线程，所有非 SyncCommand 节点在虚拟线程上执行；传统线程池作为默认模式保留
- **智能线程池** — I/O 池（8x 核心数）和 CPU 池（核心数+1），使用无界队列
- **OpenTelemetry 链路追踪** — 内置 `opentelemetry-api` 分布式追踪；每次 DAG 执行创建根 Span，每个节点创建子 Span，批量子任务各自创建 Span — 无 SDK 时为 no-op，零开销
- **Replay 执行回放** — `enableReplay()` 记录每个节点的开始/结束时间；支持文本甘特图和瀑布流时间线打印；Spring Boot Web UI 位于 `/dagflow/replay`，可配置 LRU 缓存条数
- **条件执行** — `dependIf()` / `dependIfNot()` 支持运行时分支选择；重载版本可直接使用依赖节点的返回值作为条件
- **Fallback / 默认值** — 命令可实现 `fallback(context, cause)` 在失败时返回降级结果
- **DAG 级错误处理** — `JobBuilder.onError()` 可决定抛出异常或忽略失败并查看部分结果
- **序列化** — `DagFlowContext`、`DagFlowReplay`、`NodeReplayRecord` 实现 `Serializable`
- **线程安全的 Builder** — `JobBuilder.run()` 每次执行创建独立的节点快照，同一 Builder 可并发复用
- **错误传播** — 节点异常以 `ExecutionException` 传播，下游节点自动取消
- **上下文传递** — `contextPropagator(...)` 将 SLF4J MDC（`ContextPropagator.mdc()`）与自定义 `ThreadLocal` 传递到节点、重试、批量与降级线程
- **生命周期监听与可观测** — `listener(...)` 接收 `START`/`RETRY`/`FALLBACK`/`END` 事件供指标与日志使用；回放与 OpenTelemetry Span 记录重试次数与降级标记
- **批量限流与部分结果** — `maxConcurrency(n)` 限制同时执行的批量子项数；`BatchStrategy.PARTIAL` 在部分子项失败时返回成功项
- **单次尝试超时** — `attemptTimeout(Duration)` 单独限制每次尝试，卡住即中断重试而不耗尽整个节点超时预算
- **可选依赖** — `dependOptional(...)` 允许非关键上游失败后下游照常执行，失败的可选上游结果读取为 `null`

## 模块结构

| 模块 | 说明 |
|---|---|
| `dag-flow-core` | 核心框架：DAG 构建器、运行器、命令 API、线程池 |
| `dag-flow-resilience4j` | Resilience4j 扩展（熔断器、重试、隔离仓、限流器、超时控制） |
| `dag-flow-sentinel` | Alibaba Sentinel 扩展（流控、降级、容错回退） |
| `dag-flow-spring-cloud-circuitbreaker` | Spring Cloud Circuit Breaker 抽象扩展 |
| `dag-flow-spring-boot-starter` | Spring Boot 4 自动配置 Starter |

## 快速开始

### 安装

在 `build.gradle` 中添加依赖：

```groovy
dependencies {
    // 核心模块（必选）
    implementation 'com.lesofn:dag-flow-core:1.0-SNAPSHOT'

    // Spring Boot Starter（可选 — 在 Spring Boot 应用中自动配置 dag-flow）
    implementation 'com.lesofn:dag-flow-spring-boot-starter:1.0-SNAPSHOT'

    // Resilience4j 扩展（可选）
    implementation 'com.lesofn:dag-flow-resilience4j:1.0-SNAPSHOT'

    // Alibaba Sentinel 扩展（可选）
    implementation 'com.lesofn:dag-flow-sentinel:1.0-SNAPSHOT'

    // Spring Cloud Circuit Breaker 扩展（可选）
    implementation 'com.lesofn:dag-flow-spring-cloud-circuitbreaker:1.0-SNAPSHOT'
}
```

### 1. 定义 Context

Context 承载请求数据，并提供对上游结果的访问：

```java
public class OrderContext extends DagFlowContext {
    private String orderId;
    // getters & setters
}
```

### 2. 定义命令节点

```java
// 异步 I/O 节点（运行在异步线程池）
public class FetchOrder implements AsyncCommand<OrderContext, Order> {
    @Override
    public Order run(OrderContext context) {
        return orderService.getById(context.getOrderId());
    }
}

// CPU 密集型节点（运行在计算线程池）
public class CalcDiscount implements CalcCommand<OrderContext, BigDecimal> {
    @Override
    public BigDecimal run(OrderContext context) {
        Order order = context.getResult(FetchOrder.class);
        return discountEngine.calculate(order);
    }
}
```

### 3. 构建并运行 DAG

```java
OrderContext context = new OrderContext();
context.setOrderId("12345");

try (JobBuilder<OrderContext> builder = new JobBuilder<OrderContext>()) {
    JobRunner<OrderContext> runner = builder
            .node(FetchOrder.class)
            .node(FetchUser.class)
            .node(CalcDiscount.class).depend(FetchOrder.class, FetchUser.class)
            .node(BuildResult.class).depend(CalcDiscount.class)
            .run(context);

    Result result = runner.getResult(BuildResult.class);
}
```

以上代码构建并执行如下 DAG：

```
FetchOrder   FetchUser      ← 并行执行（无相互依赖）
        \     /
      CalcDiscount           ← 等待两者完成
           |
       BuildResult
```

## 示例

可运行的端到端示例位于 `dag-flow-examples` 模块，覆盖电商价格计算、API 编排（fallback/timeout）、批量处理、Resilience4j/Sentinel/Spring Cloud Circuit Breaker 容错、虚拟线程对比、Spring Bean 依赖以及 Spring Boot 回放。

```bash
# 运行全部示例
./gradlew :dag-flow-examples:run

# 运行 Spring Boot 回放示例测试
./gradlew :dag-flow-examples:test
```

详见 [dag-flow-examples/README.md](dag-flow-examples/README.md)。

## 架构

### 命令层级

```
DagFlowCommand<C, R>                  // 基础接口: R run(C context)
├── SyncCommand<C, R>                  // 在独立 Sync 线程池执行
├── AsyncCommand<C, R>                 // 在 I/O 线程池执行
├── CalcCommand<C, R>                  // 在 CPU 线程池执行
│   ├── FunctionCommand                // Lambda Function<C, R> 包装
│   └── ConsumerCommand                // Lambda Consumer<C> 包装
└── BatchCommand<C, P, R>              // 按参数扇出 → Map<P, R>（ALL/ANY/atLeast）

扩展模块（基于 SyncCommand）：
├── Resilience4jCommand                // dag-flow-resilience4j: Resilience4j 装饰器包装
├── SentinelCommand                    // dag-flow-sentinel: Sentinel 资源包装
└── SpringCloudCircuitBreakerCommand     // dag-flow-spring-cloud-circuitbreaker: Spring Cloud Circuit Breaker 包装
```

### 核心组件

| 组件 | 说明 |
|---|---|
| `JobBuilder<C>` | 流式 API，用于 DAG 构建和节点注册（支持继承扩展） |
| `JobRunner<C>` | 基于 `CompletableFuture` 的执行引擎，支持结果获取 |
| `DagFlowContext` | 抽象 Context — 子类化以承载请求数据，并按类或节点名称访问上游结果 |
| `DagNode` | 运行时节点，包装命令及其 Future 和依赖关系 |
| `DagNodeCheck` | 基于 DFS 的环路检测，在执行前运行 |
| `DagFlowDefaultExecutor` | 异步和计算节点的默认线程池配置 |
| `DagFlowTracing` | OpenTelemetry 链路追踪工具 — 根 Span、节点 Span、批量子项 Span |
| `DagFlowReplay` | 不可变的执行记录，包含每个节点的时间数据 |
| `DagFlowReplayPrinter` | 文本甘特图和瀑布流时间线渲染器 |

### 默认线程池

| 线程池 | 核心线程数 | 最大线程数 | 队列容量 | 适用场景 |
|---|---|---|---|---|
| **Async (I/O)** | CPU × 8 | CPU × 8 | 无界 | 网络调用、数据库查询、文件 I/O |
| **Calc (CPU)** | CPU + 1 | CPU + 1 | 无界 | 计算、转换、聚合 |

线程池首次使用时按需创建守护线程，空闲 60 秒后回收；I/O 池直接以完整核心线程数启动，避免 I/O 节点在较小的核心池后排队。队列无界：过载时排队并占用内存，而不是拒绝任务，因此大批量不会因 `RejectedExecutionException` 失败。如需显式背压，请通过 `DagFlowExecutor.custom(...)` 提供有界线程池。有界线程池满载拒绝节点提交时，若节点配置了 `fallback(context, cause)` 则进入降级，否则节点以 `RejectedExecutionException` 失败。

## 进阶用法

### 自动命名

使用 `node(Class)` 时无需指定名称，dag-flow 自动生成 `className#0`、`className#1`、... 形式的名称：

```java
try (JobBuilder<OrderContext> builder = new JobBuilder<OrderContext>()) {
    builder
            .node(FetchOrder.class)       // 自动命名 "fetchOrder#0"
            .node(FetchOrder.class)       // 自动命名 "fetchOrder#1"
            .node(CalcDiscount.class)     // 自动命名 "calcDiscount#0"
            .run(context);
}
```

Lambda 节点使用 `node` 前缀：`node#0`、`node#1`、...

也可以显式指定名称：

```java
builder.node("myCustomName", FetchOrder.class);
```

### 按名称获取结果

结果可以通过节点类或节点名称获取。自动命名节点使用生成的名称（`fetchOrder#0`、`node#1` 等），显式命名节点使用指定的名称。

```java
try (JobBuilder<OrderContext> builder = new JobBuilder<OrderContext>()) {
    JobRunner<OrderContext> runner = builder
            .node("fetchOrder", FetchOrder.class)
            .node("calcDiscount", CalcDiscount.class).depend("fetchOrder")
            .run(context);

    // 按类获取
    Order order = runner.getResult(FetchOrder.class);
    Order orderFromContext = context.getResult(FetchOrder.class);

    // 按名称获取
    Order orderByName = runner.getResult("fetchOrder");
    Order orderByNameFromContext = context.getResult("fetchOrder");
}
```

`JobRunner` 和 `DagFlowContext` 都提供了 `getResult(Class)` 和 `getResult(String)`，因此无需类引用即可按名称或自动命名获取节点结果。

### Lambda 节点

轻量级逻辑无需创建类：

```java
try (JobBuilder<OrderContext> builder = new JobBuilder<OrderContext>()) {
    builder
            .node(FetchOrder.class)
            .node("format", (Function<OrderContext, String>) ctx -> {
                Order order = ctx.getResult(FetchOrder.class);
                return order.toString();
            }).depend(FetchOrder.class)
            .run(context);
}
```

### 批量命令

将一组参数扇出为并行子任务：

```java
public class BatchFetch implements BatchCommand<MyContext, Long, String> {
    @Override
    public Set<Long> batchParam(MyContext context) {
        return Set.of(1L, 2L, 3L);
    }

    @Override
    public String run(MyContext context, Long param) {
        return fetchById(param);
    }
}

// 结果为 Map<Long, String>
Map<Long, String> results = runner.getResult(BatchFetch.class);
```

#### 批量执行策略

默认情况下，`BatchCommand` 等待**所有**子任务完成。覆盖 `batchStrategy()` 可改变此行为：

| 策略 | 说明 |
|---|---|
| `BatchStrategy.ALL` | 等待所有子任务完成（默认） |
| `BatchStrategy.ANY` | **1** 个子任务完成即返回，取消其余 |
| `BatchStrategy.atLeast(n)` | **n** 个子任务成功即返回，取消其余 |
| `BatchStrategy.PARTIAL` | 等待全部子项结束，返回所有**成功**子项组成的 Map（忽略失败子项）。非空批次 0 个成功则节点失败（或执行 fallback）；空批次返回空 Map |

```java
public class FastBatchFetch implements BatchCommand<MyContext, Long, String> {
    @Override
    public Set<Long> batchParam(MyContext context) {
        return Set.of(1L, 2L, 3L, 4L, 5L);
    }

    @Override
    public String run(MyContext context, Long param) {
        return fetchFromReplica(param);
    }

    @Override
    public BatchStrategy batchStrategy() {
        return BatchStrategy.ANY;             // 最先完成的结果胜出
        // return BatchStrategy.atLeast(3);   // 等待至少 3 个完成
    }
}
```

#### 批量并发上限（maxConcurrency）

在虚拟线程或无界线程池下，默认会一次性提交全部批量子项。通过 `.maxConcurrency(n)` 限制同时执行（in-flight）的子项数：

```java
builder.node("recall", recallBatch).maxConcurrency(20);   // 最多 20 个逻辑子项进行中
```

当 `ANY`/`atLeast(n)` 已达标、节点超时或节点被取消后，尚未开始的子项不再派发。`ALL` 在第一个子项最终失败时停止派发剩余子项，并取消已提交的工作，再传播异常或执行降级。

`maxConcurrency` 限制逻辑上的进行中子项（含重试）。若超时后的旧客户端调用忽略中断，它可能与重试重叠，导致下游物理请求数超过该逻辑上限。请设置客户端自身的请求期限，需要严格限制物理请求数时使用客户端隔离仓。

#### 批量执行线程池

`BatchCommand` 可以覆盖 `executor()` 方法，让子任务在自定义执行器上运行。返回 `null`（默认）时使用 DAG 的 async 执行器。

```java
public class BatchFetch implements BatchCommand<MyContext, Long, String> {
    @Override
    public Set<Long> batchParam(MyContext context) {
        return Set.of(1L, 2L, 3L);
    }

    @Override
    public String run(MyContext context, Long param) {
        return fetchById(param);
    }

    @Override
    public Executor executor() {
        return myCustomExecutor;
    }
}
```

### 类内依赖声明

命令可以自行声明依赖关系：

```java
public class CalcDiscount implements CalcCommand<OrderContext, BigDecimal> {
    @Override
    public Class<? extends DagFlowCommand<OrderContext, ?>> dependNode() {
        return FetchOrder.class;
    }

    @Override
    public BigDecimal run(OrderContext context) { ... }
}

// Builder 中无需调用 .depend()
try (JobBuilder<OrderContext> builder = new JobBuilder<OrderContext>()) {
    builder
            .node(CalcDiscount.class)      // 自动解析对 FetchOrder 的依赖
            .run(context);
}
```

### Resilience4j 集成

使用 `dag-flow-resilience4j` 模块为 DAG 节点添加容错能力：

```java
// 添加依赖: implementation 'com.lesofn:dag-flow-resilience4j:1.0-SNAPSHOT'

CircuitBreaker cb = CircuitBreaker.of("myService", CircuitBreakerConfig.ofDefaults());
Retry retry = Retry.of("myService", RetryConfig.custom().maxAttempts(3).build());

Resilience4jCommand<MyContext, String> command =
        new Resilience4jCommand<>(ctx -> callRemoteService(ctx))
                .withCircuitBreaker(cb)
                .withRetry(retry);

try (Resilience4jJobBuilder<MyContext> builder = new Resilience4jJobBuilder<MyContext>()) {
    JobRunner<MyContext> runner = builder
            .addResilience4jNode("protectedCall", command)
            .node(DownstreamJob.class).depend("protectedCall")
            .run(context);
}
```

支持的装饰器：`CircuitBreaker`（熔断器）、`Retry`（重试）、`Bulkhead`（隔离仓）、`RateLimiter`（限流器）、`TimeLimiter`（超时控制）— 可自由组合。

### Alibaba Sentinel 集成

使用 `dag-flow-sentinel` 模块通过 Sentinel 规则保护 DAG 节点（流控、降级、热点参数等）：

```java
// 添加依赖: implementation 'com.lesofn:dag-flow-sentinel:1.0-SNAPSHOT'

import com.alibaba.csp.sentinel.slots.block.RuleConstant;
import com.alibaba.csp.sentinel.slots.block.flow.FlowRule;
import com.alibaba.csp.sentinel.slots.block.flow.FlowRuleManager;

FlowRule rule = new FlowRule();
rule.setResource("myResource");
rule.setGrade(RuleConstant.FLOW_GRADE_QPS);
rule.setCount(100);   // 100 QPS 限流
FlowRuleManager.loadRules(Collections.singletonList(rule));

SentinelCommand<MyContext, String> command =
        new SentinelCommand<>("myResource", ctx -> callRemoteService(ctx))
                .withFallback((ctx, cause) -> "fallback");

try (SentinelJobBuilder<MyContext> builder = new SentinelJobBuilder<MyContext>()) {
    JobRunner<MyContext> runner = builder
            .addSentinelNode("protectedCall", command)
            .node(DownstreamJob.class).depend("protectedCall")
            .run(context);
}
```

当 Sentinel 拦截调用（`BlockException`）或业务函数失败时，会调用 fallback。

### Spring Cloud Circuit Breaker 集成

使用 `dag-flow-spring-cloud-circuitbreaker` 模块包装任意 Spring Cloud Circuit Breaker 实现（例如 Resilience4j）：

```java
// 添加依赖: implementation 'com.lesofn:dag-flow-spring-cloud-circuitbreaker:1.0-SNAPSHOT'

CircuitBreakerFactory<?, ?> factory = ...; // 注入或手动创建
CircuitBreaker cb = factory.create("myService");

SpringCloudCircuitBreakerCommand<MyContext, String> command =
        new SpringCloudCircuitBreakerCommand<>(ctx -> callRemoteService(ctx))
                .withCircuitBreaker(cb)
                .withFallback(cause -> "fallback");

try (SpringCloudCircuitBreakerJobBuilder<MyContext> builder = new SpringCloudCircuitBreakerJobBuilder<MyContext>()) {
    JobRunner<MyContext> runner = builder
            .addCircuitBreakerNode("protectedCall", command)
            .node(DownstreamJob.class).depend("protectedCall")
            .run(context);
}
```

兼容任何 `org.springframework.cloud.client.circuitbreaker.CircuitBreaker` 实现。

### Spring Boot Starter

添加 `dag-flow-spring-boot-starter` 即可在 Spring Boot 应用中自动配置 dag-flow 引擎：

```groovy
// build.gradle
implementation 'com.lesofn:dag-flow-spring-boot-starter:1.0-SNAPSHOT'
```

安装后，`SpringContextHolder` 自动注册，`dependSpringBean()` 开箱即用，无需手动配置：

```java
// 实现 DagFlowCommand 的 Spring Bean 可直接用作 DAG 节点
@Component
public class OrderService implements AsyncCommand<OrderContext, Order> {
    @Autowired
    private OrderRepository orderRepository;

    @Override
    public Order run(OrderContext context) {
        return orderRepository.findById(context.getOrderId());
    }
}

// 在 DAG 构建中通过名称引用 Spring Bean
try (JobBuilder<OrderContext> builder = new JobBuilder<OrderContext>()) {
    builder
            .node(CalcDiscount.class)
            .dependSpringBean("orderService")   // 从 Spring ApplicationContext 中解析
            .run(context);
}
```

通过 `application.properties` / `application.yml` 配置：

```properties
# 禁用 dag-flow 自动配置（默认：true）
dagflow.enabled=false
```

### 虚拟线程 (Java 21+)

一行代码启用虚拟线程：

```java
try (JobBuilder<MyContext> builder = new JobBuilder<MyContext>()) {
    JobRunner<MyContext> runner = builder
            .useVirtualThreads()                   // 启用虚拟线程
            .node(FetchOrder.class)                // AsyncCommand → 虚拟线程
            .node(FetchUser.class)                 // AsyncCommand → 虚拟线程
            .node(CalcDiscount.class).depend(FetchOrder.class, FetchUser.class)
            .run(context);
}
```

- `SyncCommand` — 仍在独立 Sync 线程池上执行
- `AsyncCommand` / `CalcCommand` — 在虚拟线程上执行，替代传统线程池
- 不调用 `useVirtualThreads()` 时，使用传统 I/O 和 CPU 线程池（默认行为）

### OpenTelemetry 链路追踪

dag-flow 自动为每次 DAG 执行创建分布式追踪 Span。当 classpath 中包含 `opentelemetry-api` 时：

- 每次 DAG 执行创建**根 Span**（`dagflow.run`），包含 `dagflow.node.count` 属性
- 每个**节点**创建子 Span（`dagflow.node.<name>`），包含 `dagflow.node.name` 和 `dagflow.node.type` 属性
- 每个**批量子任务**创建独立子 Span（`dagflow.batch.<name>`），包含 `dagflow.batch.param` 属性

未配置 OpenTelemetry SDK 时，所有追踪操作均为 **no-op**，零性能开销。

```java
// 方式一：使用 GlobalOpenTelemetry（默认 — 零配置）
// 按常规方式全局配置 OpenTelemetry SDK 即可

// 方式二：提供自定义实例
DagFlowTracing.setOpenTelemetry(myOpenTelemetrySdk);

// 正常运行 DAG — Span 自动创建
try (JobBuilder<MyContext> builder = new JobBuilder<MyContext>()) {
    builder
            .node(FetchOrder.class)
            .node(CalcDiscount.class).depend(FetchOrder.class)
            .run(context);

    // 重置为 GlobalOpenTelemetry
    DagFlowTracing.setOpenTelemetry(null);
}
```

Spring Boot 配置：

```properties
# 禁用链路追踪（默认：true）
dagflow.tracing-enabled=false
```

### Replay 执行回放

启用执行分析，记录每个节点的执行时间。执行完成后可打印文本甘特图或瀑布流时间线：

```java
try (JobBuilder<MyContext> builder = new JobBuilder<MyContext>()) {
    JobRunner<MyContext> runner = builder
            .enableReplay()                           // 启用执行记录
            .node(FetchOrder.class)
            .node(FetchUser.class)
            .node(CalcDiscount.class).depend(FetchOrder.class, FetchUser.class)
            .node(BuildResult.class).depend(CalcDiscount.class)
            .run(context);

    // 获取执行记录
    DagFlowReplay replay = runner.getReplayRecord();

    // 打印文本甘特图
    System.out.println(replay.toGantt());

    // 打印 Chrome DevTools 风格的瀑布流时间线
    System.out.println(replay.toTimeline());
}
```

甘特图输出示例：

```
DAG Execution [4 nodes, 250ms, SUCCESS]  14:30:05.123
──────────────────────────────────────────────────────────────
FetchOrder   |████████████                                  |   0- 120ms [Async]
FetchUser    |██████                                        |   0-  60ms [Async]
CalcDiscount |            ██████████████                    | 120- 220ms [Calc]
BuildResult  |                          ████                | 220- 250ms [Sync]
──────────────────────────────────────────────────────────────
```

瀑布流时间线输出示例：

```
DAG Timeline [4 nodes, 250ms, SUCCESS]  14:30:05.123
──────────────────────────────────────────────────────────────
             0ms   50ms  100ms 150ms 200ms 250ms
             |     |     |     |     |     |
FetchOrder   ██████████████░░░░░░░░░░░░░░░░  120ms  Async  pool-1-thread-2
FetchUser    ████████░░░░░░░░░░░░░░░░░░░░░░   60ms  Async  pool-1-thread-3
CalcDiscount ░░░░░░░░░░░░██████████████░░░░  100ms  Calc   ForkJoin-1
BuildResult  ░░░░░░░░░░░░░░░░░░░░░░░░████░░   30ms  Sync   main
──────────────────────────────────────────────────────────────
```

**Spring Boot Web UI：** 使用 `dag-flow-spring-boot-starter` 时，启用 replay Web 端点：

```properties
# application.properties
dagflow.replay-enabled=true
dagflow.replay-cache-size=100   # LRU 缓存：保留最近 N 条执行记录（默认：100）
```

访问 `http://localhost:8080/dagflow/replay` 即可查看交互式 HTML 瀑布流可视化。

| 端点 | 说明 |
|---|---|
| `GET /dagflow/replay` | HTML 执行记录列表 |
| `GET /dagflow/replay/{id}` | HTML 详情（含瀑布流图表） |
| `GET /dagflow/replay/{id}/text` | 纯文本甘特图 + 时间线 |
| `GET /dagflow/replay/api` | JSON 列表 |
| `GET /dagflow/replay/api/{id}` | JSON 详情 |

### 自定义线程池

为特定节点覆盖默认线程池：

```java
// 在命令类中逐节点覆盖
public class CustomJob implements AsyncCommand<MyContext, String> {
    @Override
    public Executor executor() {
        return myCustomExecutor;
    }
    // ...
}

// BatchCommand 可以覆盖子任务使用的执行器
public class CustomBatch implements BatchCommand<MyContext, Long, String> {
    @Override
    public Executor executor() {
        return myCustomExecutor;
    }
    // ...
}

// 或为 Lambda 节点传入线程池
builder.node("custom", myFunction, myExecutor);
```


## 单次尝试超时（attemptTimeout）

`timeout(Duration)` 限制整个节点（含所有重试）的总耗时；`attemptTimeout(Duration)` 单独限制**每一次尝试**：

```java
try (JobBuilder<MyContext> builder = new JobBuilder<MyContext>()) {
    builder.node("llm", llmCall)
           .attemptTimeout(Duration.ofSeconds(3))   // 单次尝试最多 3 秒
           .retry(2, Duration.ofMillis(200))         // 超时或其他可重试异常后最多重试 2 次
           .run(context);
}
```

- 也可在命令上重写 `default Duration attemptTimeout()`；Builder 的 `.attemptTimeout(...)` 优先。
- 单次尝试超时后抛出 `java.util.concurrent.TimeoutException`，中断该次尝试线程，并按正常重试 / `retryWhen` / fallback 规则处理，不影响其他尝试。
- 配置了 `attemptTimeout` 的尝试仍在节点配置的执行器上执行，保持线程类型和并发上限。不响应中断的旧调用会继续占用工作线程，重试需要有空闲线程；请同时配置客户端请求期限及节点或 DAG 总超时。
- 节点 `timeout(...)` 和 `dagTimeout(...)` 仍限制总预算；取消与节点超时也会立即解除对进行中尝试的等待。

## 可选依赖（dependOptional）

对于“推荐挂了，主流程照常”的非关键上游：

```java
builder.node("profile", profileFetch)
       .node("rank", rankCompute).depend("mainInput").dependOptional("profile")
       .run(context);
```

支持 `dependOptional(String...)` 与 `dependOptional(Class...)`：

- **保持先后顺序**：`rank` 等待所有必需与可选依赖全部**结束**（成功、失败、超时或取消）后才执行。
- 若 `profile` 失败、超时或被取消（且自身 fallback 未成功），`rank` 仍然执行，`context.getResult("profile")` 返回 `null`（`runner.getResult("profile")` 同样返回 `null`）。若 `profile` 成功或经自身 fallback 降级成功，则传递对应结果。
- 必需依赖行为不变：必需上游失败则下游不执行、DAG 失败。
- 可选子图（包括它的必需上游）失败时，不会导致 DAG 整体失败或在 `failFast(true)` 下取消无关节点。输出节点及其必需上游仍必须成功。同一条边同时声明为必需和可选时，必需声明优先，与声明顺序无关。
- 可选依赖同样参与环路检测。

## 上下文传递（MDC 与 ThreadLocal）

默认情况下节点、重试或 fallback 线程读取不到调用方的 `ThreadLocal` 和 MDC。在 Builder 上配置 `ContextPropagator`：

```java
import com.lesofn.dagflow.context.ContextPropagator;

builder.contextPropagator(ContextPropagator.mdc());          // 内置 SLF4J MDC

ContextPropagator combined = ContextPropagator.combine(      // 组合 MDC 与业务 ThreadLocal
        ContextPropagator.mdc(),
        ContextPropagator.of(TenantContextHolder.TENANT));
```

- 内置实现：`MdcContextPropagator`、`ThreadLocalContextPropagator`（可用 `new ThreadLocalContextPropagator<>(holder, copier)` 深拷贝可变值）、`ContextPropagator.combine(...)`；也可自行实现 `ContextPropagator` 接入其他上下文框架。
- **每次运行在调用 `run(context)` 的线程上捕获一次快照**，因此由上游工作线程触发启动的下游节点也能拿到原始请求的 traceId。`ThreadLocal` 的 `copier` 会复制捕获值，并在每个任务安装时再复制一次；自定义传播器应在 `wrap` 内隔离可变值。
- 覆盖条件判断、每次尝试、重试、批量子项、超时回调与 fallback；工作线程执行完单元任务后会在 `finally` 中恢复原有上下文，不会污染线程池后续任务。运行期使用 MDC 时需确保类路径上有支持 MDC 的 SLF4J 绑定（如 Logback 或 Log4j2 绑定）。

## 节点监听器与降级/重试可观测

通过 `builder.listener(...)` 可注册多个 `DagFlowListener`，接口方法为 `onEvent(DagFlowEvent event)`，共四类事件：

| 事件 | 触发时机 | 关键字段 |
|---|---|---|
| `START` | 节点开始执行（一次；跳过节点的节点不发 START） | `attempt=1`、`nodeName`、`nodeType`、`threadName` |
| `RETRY` | 尝试失败并安排重试 | `attempt`（即将执行的 1-based 次数）、`retryCount`、`error` |
| `FALLBACK` | 已认领 fallback（重试耗尽、超时、批量失败或线程池拒绝） | `error`（原因，超时为 `TimeoutException`）、`attempt`（已执行尝试数） |
| `END` | 节点到达终态（`run()` 返回前保证已发布） | `state`（`NodeState`）、`degraded`、`attempt`、`retryCount`、`durationMs`、`error` |

- 监听回调使用捕获的调用方上下文，外部线程取消时的 END 事件也会传递上下文。监听器抛出的异常会被捕获记录，不影响 DAG 和其他监听器。指标统计、日志与告警都可直接基于这一个接口实现。监听回调应快速返回：框架等待终态通知完成，因此慢监听器仍会延迟它所属的请求。计时线程将超时、重试和 DAG 取消触发动作交给共享的守护平台线程缓存池，不依赖虚拟线程载体；工作线程空闲 60 秒后回收。大量节点同时超时且监听器阻塞时，可能临时创建很多平台线程。
- **回放**：`NodeReplayRecord` 新增 `getAttemptCount()`、`getRetryCount()`、`isDegraded()`。fallback 成功的节点 `degraded=true` 且甘特图标记 `DEGRADED`；节点超时后 fallback 成功仍保留 `state = TIMEOUT` 且 `degraded = true`。
- **OpenTelemetry**：节点 Span 增加 `dagflow.attempt.count`、`dagflow.retry.count`、`dagflow.degraded` 属性以及 `dagflow.retry`、`dagflow.fallback` 事件（fallback 原因同时记录 exception 事件），使降级流量可以被监控检索出来。

## 项目结构

```
dag-flow/
├── dag-flow-core/                           # 核心模块
│   └── src/main/java/com/lesofn/dagflow/
│       ├── JobBuilder.java                  # 流式 DAG 构建（支持扩展）
│       ├── JobRunner.java                   # CompletableFuture 执行引擎
│       ├── api/
│       │   ├── DagFlowCommand.java          # 基础命令接口
│       │   ├── SyncCommand.java             # 同步命令
│       │   ├── AsyncCommand.java            # 异步 (I/O) 命令
│       │   ├── CalcCommand.java             # CPU 密集型命令
│       │   ├── BatchCommand.java            # 批量扇出命令
│       │   ├── BatchStrategy.java           # 批量策略：ALL / ANY / atLeast(N)
│       │   ├── context/                     # Context 和注入接口
│       │   ├── depend/                      # 依赖声明接口
│       │   └── function/                    # Lambda 包装器
│       ├── exception/                       # DagFlowBuildException, CycleException 等
│       ├── executor/                        # 默认线程池配置
│       ├── model/                           # DagNode, DagNodeCheck, DagNodeFactory
│       ├── replay/                          # Replay 执行回放（DagFlowReplay, Printer）
│       ├── tracing/                         # OpenTelemetry 链路追踪 (DagFlowTracing)
│       └── spring/                          # 可选的 Spring 集成
├── dag-flow-resilience4j/                   # Resilience4j 扩展模块
│   └── src/main/java/com/lesofn/dagflow/resilience4j/
│       ├── Resilience4jCommand.java         # Resilience4j 装饰器包装
│       └── Resilience4jJobBuilder.java      # 提供 addResilience4jNode() 的构建器
├── dag-flow-sentinel/                       # Alibaba Sentinel 扩展模块
│   └── src/main/java/com/lesofn/dagflow/sentinel/
│       ├── SentinelCommand.java             # Sentinel 资源包装
│       └── SentinelJobBuilder.java        # 提供 addSentinelNode() 的构建器
├── dag-flow-spring-cloud-circuitbreaker/    # Spring Cloud Circuit Breaker 扩展模块
│   └── src/main/java/com/lesofn/dagflow/springcloud/circuitbreaker/
│       ├── SpringCloudCircuitBreakerCommand.java   # 熔断器包装
│       └── SpringCloudCircuitBreakerJobBuilder.java # 提供 addCircuitBreakerNode() 的构建器
└── dag-flow-spring-boot-starter/            # Spring Boot 4 自动配置 Starter
    └── src/main/java/com/lesofn/dagflow/spring/boot/
        ├── autoconfigure/
        │   ├── DagFlowAutoConfiguration.java    # 自动注册 SpringContextHolder + replay Bean
        │   └── DagFlowProperties.java           # dagflow.enabled, replay-enabled 等配置
        └── replay/
            ├── DagFlowReplayStore.java          # 执行记录 LRU 缓存
            └── DagFlowReplayController.java     # Web 端点 (/dagflow/replay)
```

## 性能基准测试

传统线程池 vs 虚拟线程对比（Java 21, 8 vCPU）：

| 场景 | 传统线程池 | 虚拟线程 | 加速比 |
|---|---|---|---|
| 10 个并行 I/O 节点（每个 100ms） | 200.97 ms | 101.24 ms | **1.99x** |
| 50 个并行 I/O 节点（每个 50ms） | 302.88 ms | 58.43 ms | **5.18x** |
| 100 个并行 I/O 节点（每个 20ms） | 222.91 ms | 26.19 ms | **8.51x** |
| 8 个并行 CPU 节点 | 4.65 ms | 4.47 ms | 1.04x |
| 混合 DAG（5 I/O → CPU → I/O） | 102.71 ms | 102.53 ms | 1.00x |
| 多层 DAG（3 层 × 10 节点，30ms） | 121.80 ms | 62.03 ms | **1.96x** |

**关键结论：**
- 虚拟线程在 **I/O 密集型** 场景表现突出 — 100 个并发阻塞节点时最高 **8.5 倍**提速
- **CPU 密集型** 任务应使用有界平台线程池：虚拟线程共享有限的载体线程，长时间计算会延迟其他虚拟线程任务
- 并发 I/O 节点越多，虚拟线程相比固定大小线程池的优势越明显

自行运行基准测试：

```bash
./gradlew :dag-flow-core:benchmark    # 仅运行基准测试（不包含在默认 test 中）
```

## 构建与测试

```bash
./gradlew build                                 # 构建所有模块
./gradlew test                                  # 运行所有测试（Spock + JUnit Platform）
./gradlew :dag-flow-core:test                  # 仅运行核心模块测试
./gradlew :dag-flow-resilience4j:test          # 仅运行 Resilience4j 测试
./gradlew :dag-flow-sentinel:test             # 仅运行 Sentinel 测试
./gradlew :dag-flow-spring-cloud-circuitbreaker:test  # 仅运行 Spring Cloud Circuit Breaker 测试
./gradlew :dag-flow-spring-boot-starter:test   # 仅运行 Spring Boot Starter 测试
./gradlew :dag-flow-core:benchmark             # 运行性能基准测试
./gradlew clean build                           # 清理后构建
```

## 环境要求

- **Java** 21+
- **Gradle** 9.5.1（已包含 Wrapper）

## 许可证

[Apache License 2.0](LICENSE)

## 执行语义与资源管理

复用配置完成的 `JobBuilder` 处理并发请求，并在应用关闭时调用 `close()`；单次执行使用 try-with-resources。自有线程池首次使用时创建并由 Builder 关闭；通过 `executor(...)` 传入的 `DagFlowExecutor` 归调用方所有，可能被多个 Builder 共享，必须由调用方关闭（关闭某个 Builder 不会关闭共享池）。默认池使用无界队列，多余任务排队而非拒绝；需要背压时请传入有界线程池。关闭 Builder 会取消自身的执行（含等待重试的任务）并关闭自有线程池（多个池共用一个等待截止时间），不影响共享池上其他 Builder 的执行。任务运行在调用方线程上时（同线程执行器或已满的 `CallerRunsPolicy` 线程池），取消可能中断正在运行的任务，但任务结束时会清除框架自身发出的中断标记，不影响调用方后续工作。超时降级在虚拟线程上运行，不会卡在已满的线程池队列中，也不受节点线程池线程数限制。运行在虚拟线程上的 fallback 和失败尝试处理仍可能被忙碌的载体线程延迟，请避免在虚拟线程上执行 CPU 密集型任务；Java 21 中在 `synchronized` 内阻塞也会固定载体线程。配置了 `attemptTimeout` 的普通阻塞尝试成功后直接在原工作线程发布结果。被拒绝时的降级仅在线程池仍存活（过载背压）时触发；线程池已关闭后继续运行 Builder 会直接以 `RejectedExecutionException` 失败。

关闭共享 `DagFlowExecutor` 时，会在统一截止时间内等待自有线程池完成任务（默认 5 秒），随后取消登记在该执行器上的所有未结束 DAG，包括等待重试的任务和被丢弃的排队任务。关闭过程被中断时也会执行取消。调用方提供的线程池仍保持开启。执行器开始关闭后，新执行会以 `RejectedExecutionException` 失败。

DAG 超时从根节点提交前计时，超时和取消阻止下游节点及重试启动，并中断已提交任务。ANY / AT_LEAST_N 达到所需成功数后中断其余批任务。中断需要客户端配合，不响应中断的客户端必须自行设置请求超时。节点超时调用 fallback，回放仍记录 TIMEOUT，追踪仍记录错误。默认等待其他节点，`failFast(true)` 可开启快速失败。

`retry(count, delay, predicate, true)` 支持按异常类型筛选及指数退避；Error 不重试且不进入 fallback。多个条件以 AND 合并；同类节点按首次注册顺序查询，多个实例请用名称区分。

DynamicDag 复用 JobBuilder 的执行、超时、重试、错误处理和回放配置。执行失败后可从 `context.getReplayRecord()` 取得记录。通过 starter 的 `DagFlowJobBuilderFactory` 创建的 Builder，在 `dagflow.replay-enabled=true` 时自动记录并保存回放。直接创建的 Builder 可调用 `replaySink(store::put)`，或手动保存 `enableReplay()` 的记录。回放接口须配置应用鉴权和网络访问控制，默认追踪不写入批参数。

发布命令：`./gradlew publish -PdagflowRepositoryUrl=https://your-repository.example/snapshots`，凭据使用 DAGFLOW_REPOSITORY_USERNAME / DAGFLOW_REPOSITORY_PASSWORD 环境变量；本地集成可用 publishToMavenLocal。本项目未声明 Maven Central 已发布版本。CI 在 Java 21 和 25 执行构建、测试、基准及示例。

依赖版本已锁定。升级依赖时，明确更新所有模块的锁文件：

```bash
./gradlew \
    :dag-flow-core:dependencies \
    :dag-flow-resilience4j:dependencies \
    :dag-flow-sentinel:dependencies \
    :dag-flow-spring-cloud-circuitbreaker:dependencies \
    :dag-flow-spring-boot-starter:dependencies \
    :dag-flow-examples:dependencies --write-locks
```

一起审查锁文件与依赖校验元数据的变化。接入时的行为变化见[发布说明](docs/release-notes.md)。

AI 示例使用模拟客户端展示多路召回、合并和主模型超时切换备用模型，不封装模型 SDK。试点评估 P95 延迟、超时后继续调用的数量和线程峰值；长周期 Agent、人工审批和持久化工作流不属于本框架范围。

以下 API 细节与英文文档保持一致：

## 超时控制

dag-flow 支持节点和整个 DAG 的超时，避免无限等待。

### 构建器配置节点超时

```java
try (JobBuilder<OrderContext> builder = new JobBuilder<OrderContext>()) {
    builder
            .node(FetchOrder.class).timeout(Duration.ofSeconds(3))   // 3s timeout for this node
            .node(CalcDiscount.class).depend(FetchOrder.class)
            .run(context);
}
```

### 命令声明节点超时

命令可以通过覆盖 `timeout()` 声明超时：

```java
public class FetchOrder implements AsyncCommand<OrderContext, Order> {
    @Override
    public Duration timeout() {
        return Duration.ofSeconds(3);   // declare timeout in the command itself
    }

    @Override
    public Order run(OrderContext context) {
        return orderService.getById(context.getOrderId());
    }
}
```

构建器设置的超时优先于命令声明。

### DAG 超时

```java
try (JobBuilder<OrderContext> builder = new JobBuilder<OrderContext>()) {
    builder
            .node(FetchOrder.class)
            .node(CalcDiscount.class).depend(FetchOrder.class)
            .dagTimeout(Duration.ofSeconds(10))   // entire DAG must finish in 10s
            .run(context);
}
```

节点超时会中断工作并调用已配置的 fallback；没有 fallback 时，以 TimeoutException 失败，run() 向调用方抛出 ExecutionException。DAG 超时会取消其余节点。

## 轻量重试

core 模块内置节点重试，无需外部依赖：

```java
try (JobBuilder<OrderContext> builder = new JobBuilder<OrderContext>()) {
    builder
            .node(FetchOrder.class).retry(3, Duration.ofMillis(100))   // 3 retries, 100ms delay
            .node(CalcDiscount.class).depend(FetchOrder.class)
            .run(context);
}
```

- 节点失败后最多重试 maxRetries 次，重试之间等待指定间隔。
- 重试耗尽后传播异常，或调用已配置的 fallback。
- 每个节点使用独立的重试策略。
- 批任务的每一项分别重试。

## 条件执行

使用 dependIf() 和 dependIfNot()，根据上游结果在运行时选择分支：

```java
try (JobBuilder<OrderContext> builder = new JobBuilder<OrderContext>()) {
    builder
            .node(CheckVip.class)
            .node(VipDiscount.class)
                .dependIf(CheckVip.class, ctx -> ctx.getResult(CheckVip.class))
            .node(NormalDiscount.class)
                .dependIfNot(CheckVip.class, ctx -> ctx.getResult(CheckVip.class))
            .node(BuildResult.class).depend(VipDiscount.class, NormalDiscount.class)
            .run(context);
}
```

```
                CheckVip
               /        \
   [if true]  /          \  [if false]
    VipDiscount    NormalDiscount
               \        /
              BuildResult       ← 从执行的分支取得非 null 结果
```

- dependIf(dep, predicate)：增加依赖，条件为 true 时执行。
- dependIfNot(dep, predicate)：增加依赖，条件为 false 时执行。
- 跳过的节点返回 null，仍触发下游。
- 所有依赖完成后才计算条件，此时可调用 ctx.getResult()。

## Fallback 与默认值

命令可以定义 fallback()，在失败时返回降级结果：

```java
public class FetchOrder implements AsyncCommand<OrderContext, Order> {
    @Override
    public Order run(OrderContext context) throws Exception {
        return orderService.getById(context.getOrderId());   // may throw
    }

    @Override
    public Order fallback(OrderContext context, Throwable cause) {
        return Order.empty();   // return a default/degraded result
    }

    @Override
    public boolean hasFallback() {
        return true;   // must return true to enable fallback
    }
}
```

- 节点失败且重试耗尽、节点超时或有界线程池拒绝提交时调用 fallback(context, cause)。Error 不进入 fallback。
- 每个节点最多启动一次 fallback，批量失败、批量任务被拒绝或 `batchParam` 异常也会进入 fallback。超时、拒绝、异步 stage 和受单次超时监督的尝试，其 fallback 在虚拟线程上运行；普通未受监督的失败 fallback 在节点执行线程上运行。虚拟线程上的 fallback 不受节点线程池线程数限制，大量节点同时降级时请在 fallback 内使用 `Bulkhead` 或信号量保护备用服务（整体上限仍由 `dagTimeout` 保证）。
- fallback 成功时，节点返回降级结果。
- 下游可将降级结果作为正常结果使用。
- fallback 自身失败时继续传播异常。
- hasFallback() 必须返回 true 才启用降级。

**组合重试与降级：**

```java
try (JobBuilder<OrderContext> builder = new JobBuilder<OrderContext>()) {
    builder
            .node(FetchOrder.class).retry(2, Duration.ofMillis(100))   // retry 2 times, then fallback
            .run(context);
}
```


同一 JVM 存在多个 Spring 上下文时，在注册 Bean 依赖之前为构建器调用 `springContext(applicationContext)`；遗留静态 SpringContextHolder 默认解析最近注入的上下文。

更新依赖时，使用全新的 GRADLE_USER_HOME 生成校验元数据，覆盖父 POM 和 Gradle module 文件。随后启用严格校验运行构建，并由 CI 验证新缓存的依赖图。

## 异步客户端与类型安全引用

客户端返回 `CompletionStage<R>` 时，使用 `CompletionStageCommand<C,R>` 或 `stageNode`。框架等待 stage 的实际结果后启动下游，等待期间释放节点线程池工作线程。

```java
NodeRef<String> profile = NodeRef.of("profile", String.class);
builder.stageNode(profile, ctx -> client.fetchProfile(ctx))
       .node("use", (Function<MyContext, String>) ctx -> ctx.getResult(profile))
       .depend(profile);
String result = builder.run(context).getResult(profile);
```

`NodeRef` 在注册、依赖与结果读取之间携带名称和结果类型。类型不同的引用在声明依赖时被拒绝；实际结果会检查类型。标量使用包装类，集合元素仍受 Java 泛型擦除限制。stage 支持重试、单次/节点超时及降级。取消优先作用于实现 `Future` 的原始 stage，否则作用于 `toCompletableFuture()`；是否传到网络请求由客户端适配器决定。`runAsync` 应及时返回 stage，客户端自身也须配置期限。

## 提前校验、导图与嵌套保护

`builder.validate()` 在不执行命令、不启动线程的情况下检查环、缺失依赖、超时配置及批量配置。`describe()` 返回不可变结构，`toMermaid()` 输出图：实线表示必需依赖、虚线表示可选依赖，自动生成 ID 并转义节点名称。

内层或外层配置了 `dagTimeout`（旧版 Builder 总超时也算）时，允许同步嵌套共享同一个平台执行器，线程池饥饿风险警告在每个 `DagFlowExecutor` 上仅打印一次。两者都没有 DAG 总超时时才拒绝。需要保证内层独立推进时使用独立执行器；协作式 I/O 可用虚拟线程。命令直接使用的外部线程池仍由应用自行处理嵌套和关闭。

## 退避上限与抖动

```java
builder.node("remote", remoteCall)
       .retry(3, RetryBackoff.exponential(Duration.ofMillis(100), Duration.ofSeconds(2), 0.3));
```

延迟指数增长到上限，添加对称随机抖动（上例 ±30%）后再次限制上限。第三个参数可传重试异常谓词。原有固定延迟与布尔指数退避重载继续可用。

## 自动回放与 Spring 托管资源

普通 Java 可调用 `replaySink(sink)` 自动开启回放，成功、失败、取消以及 IGNORE 后都在 `run` 返回或抛出前保存一次；保存异常仅记录日志，不影响 DAG 结果。

Spring 中注入 `DagFlowJobBuilderFactory`，用 `factory.<MyContext>newBuilder()` 创建 Builder，自动接入监听器 bean、上下文传播器、共享执行器与回放保存。关闭某个 Builder 只取消自身执行，关闭 Spring 上下文会关闭共享执行器并取消未完成请求。

```yaml
dagflow:
  replay-enabled: true
  replay-auto-save: true
  context-propagation-enabled: true
  executor:
    virtual-threads: false
    async-threads: 16
    calc-threads: 4
    sync-threads: 2
    queue-capacity: 100
```

工厂创建的服务可以在同一个平台池上嵌套调用，只需在内层或外层设置 DAG 总超时，例如外层使用 `factory.<MyContext>newBuilder().dagTimeout(Duration.ofSeconds(2))`。

自定义 `DagFlowExecutor` bean 优先。`queue-capacity=0` 表示无界队列；虚拟线程模式下 async/calc 使用虚拟线程，平台池大小和队列配置不生效。`replay-auto-save=false` 仍记录工厂创建的执行，但不保存。直接 `new JobBuilder` 仍使用自身配置。

## Spring AI 实际客户端示例

`SpringAiOrchestrationExample` 使用 Spring AI 2.0.4 流式模型，实现双路召回、合并、单次超时和主备切换。设置 `DAGFLOW_AI_BASE_URL`（含 `/v1`）、`DAGFLOW_AI_API_KEY`、`DAGFLOW_AI_PRIMARY_MODEL`、`DAGFLOW_AI_BACKUP_MODEL` 后运行 `./gradlew :dag-flow-examples:runSpringAi`；它通过独立任务运行。

测试使用真实 Spring AI HTTP 流式客户端连接本地服务器，确认主模型订阅在超时后被取消，备用模型返回答案。真实供应商取消、计费和 token 统计仍需部署验证，应用可通过 Spring AI 观测与 DAG 监听器记录。

## 可复现随机测试与发布产物

`./gradlew :dag-flow-core:stressTest -PdagflowStressIterations=2000 -PdagflowStressSeed=20261231` 生成依赖结构及超时、重试、降级、批量、取消和多种执行器组合，检查终态回放、一次 END、至多一次 fallback、事件顺序与调用线程上下文。每日任务覆盖 Java 21/25，失败信息携带 seed 和执行序号。

产物包含源码 JAR、许可证、项目地址和 SCM POM 信息。用 `-PdagflowVersion=1.0.0-RC1` 构建候选版本，默认仍为 `1.0-SNAPSHOT`。能力映射与部署验证边界见 [roadmap 实施说明](docs/roadmap-implementation.md)。
