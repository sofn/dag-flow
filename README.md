<div align="center">

# dag-flow

**A DAG-based parallel computation framework for Java**

Simplify multi-threaded task orchestration — declare dependencies, and the framework maximizes parallelism automatically.

[![Java](https://img.shields.io/badge/Java-21%2B-blue?logo=openjdk)](https://openjdk.org/)
[![Gradle](https://img.shields.io/badge/Gradle-9.5.1-02303A?logo=gradle)](https://gradle.org/)
[![License](https://img.shields.io/badge/License-Apache%202.0-green)](LICENSE)

[**English**](README.md) | [**中文**](README_zh.md)

</div>

---

## Features

- **DAG-based parallel execution** — Automatically maximizes parallelism based on declared dependencies using `CompletableFuture`
- **Multiple command types** — `SyncCommand` (dedicated sync thread pool), `AsyncCommand` (I/O pool), `CalcCommand` (CPU pool), `BatchCommand` (fan-out with ALL/ANY/AT_LEAST_N strategies)
- **Cycle detection** — DFS-based cycle detection before execution with clear error reporting
- **Fluent builder API** — Chain `.node().depend()` calls; builder is reusable across runs
- **Auto-naming** — `node(Class)` auto-generates names (`fetchOrder#0`, `fetchOrder#1`, ...); `node(Function)` uses `node#0`, `node#1`, ...
- **Lambda support** — `node()` accepts `Function<C, R>` or `Consumer<C>` for lightweight nodes
- **Extensible architecture** — `JobBuilder` is designed for extension; create custom builders for third-party integrations
- **Resilience4j integration** — `dag-flow-resilience4j` module provides CircuitBreaker, Retry, Bulkhead, RateLimiter, TimeLimiter support
- **Alibaba Sentinel integration** — `dag-flow-sentinel` module provides flow control, degrade, and fallback support via Sentinel `SphU.entry()`
- **Spring Cloud Circuit Breaker integration** — `dag-flow-spring-cloud-circuitbreaker` module wraps nodes with Spring Cloud `CircuitBreaker` abstraction
- **Spring Boot Starter** — `dag-flow-spring-boot-starter` auto-configures dag-flow engine; `dependSpringBean()` works out of the box
- **Virtual threads** — `useVirtualThreads()` enables Java 21 virtual threads for all non-sync nodes; traditional thread pools remain the default
- **Smart thread pools** — I/O pool (8x cores) and CPU pool (cores+1) with unbounded queues
- **OpenTelemetry tracing** — Built-in distributed tracing via `opentelemetry-api`; creates root span per DAG run, child spans per node, and batch-item spans — no-op when SDK is absent
- **Replay profiling** — `enableReplay()` records per-node start/end timing; print text-based Gantt charts and waterfall timelines; Spring Boot web UI at `/dagflow/replay` with configurable LRU cache
- **Node timeout** — Per-node and DAG-level timeout support via a scheduler; declare via builder `.timeout()` or command `timeout()` method
- **Lightweight retry** — Built-in per-node retry with configurable max attempts and delay — no external dependencies needed
- **Conditional execution** — `dependIf()` / `dependIfNot()` enable runtime branch selection; result-aware overloads receive the dependency's typed return value
- **Fallback / default values** — Commands can define `fallback(context, cause)` to return degraded results on failure
- **DAG-level error handling** — `JobBuilder.onError()` lets you decide whether to rethrow or ignore a failed run and inspect partial results
- **Serialization** — `DagFlowContext`, `DagFlowReplay`, and `NodeReplayRecord` are `Serializable`
- **Thread-safe builder** — `JobBuilder.run()` creates per-execution node snapshots; the same builder can be reused concurrently
- **Error propagation** — Node exceptions propagate as `ExecutionException`; downstream nodes are cancelled
- **Context propagation** — `contextPropagator(...)` propagates SLF4J MDC (`ContextPropagator.mdc()`) and custom `ThreadLocal`s to node, retry, batch and fallback threads
- **Lifecycle listener observability** — `listener(...)` receives `START`/`RETRY`/`FALLBACK`/`END` events for metrics and logging; replay and OpenTelemetry spans record retry counts and degradation flags
- **Batch throttling & partial results** — `maxConcurrency(n)` bounds concurrent batch items; `BatchStrategy.PARTIAL` keeps successful items when others fail
- **Per-attempt timeout** — `attemptTimeout(Duration)` bounds each attempt individually and retries hung calls without consuming the whole node budget
- **Optional dependencies** — `dependOptional(...)` lets downstream nodes run even when non-critical upstreams fail, seeing `null` for failed optional results

## Module Structure

| Module | Description |
|---|---|
| `dag-flow-core` | Core framework: DAG builder, runner, command API, thread pools |
| `dag-flow-resilience4j` | Resilience4j extension (CircuitBreaker, Retry, Bulkhead, RateLimiter, TimeLimiter) |
| `dag-flow-sentinel` | Alibaba Sentinel extension (flow control, degrade, fallback) |
| `dag-flow-spring-cloud-circuitbreaker` | Spring Cloud Circuit Breaker abstraction extension |
| `dag-flow-spring-boot-starter` | Spring Boot 4 auto-configuration starter |

## Quick Start

### Installation

Add to your `build.gradle`:

```groovy
dependencies {
    // Core (required)
    implementation 'com.lesofn:dag-flow-core:1.0-SNAPSHOT'

    // Spring Boot Starter (optional — auto-configures dag-flow in Spring Boot apps)
    implementation 'com.lesofn:dag-flow-spring-boot-starter:1.0-SNAPSHOT'

    // Resilience4j extension (optional)
    implementation 'com.lesofn:dag-flow-resilience4j:1.0-SNAPSHOT'

    // Alibaba Sentinel extension (optional)
    implementation 'com.lesofn:dag-flow-sentinel:1.0-SNAPSHOT'

    // Spring Cloud Circuit Breaker extension (optional)
    implementation 'com.lesofn:dag-flow-spring-cloud-circuitbreaker:1.0-SNAPSHOT'
}
```

### 1. Define a Context

The context carries request data and provides access to upstream results:

```java
public class OrderContext extends DagFlowContext {
    private String orderId;
    // getters & setters
}
```

### 2. Define Command Nodes

```java
// Async I/O node (runs on async thread pool)
public class FetchOrder implements AsyncCommand<OrderContext, Order> {
    @Override
    public Order run(OrderContext context) {
        return orderService.getById(context.getOrderId());
    }
}

// CPU-bound node (runs on calc thread pool)
public class CalcDiscount implements CalcCommand<OrderContext, BigDecimal> {
    @Override
    public BigDecimal run(OrderContext context) {
        Order order = context.getResult(FetchOrder.class);
        return discountEngine.calculate(order);
    }
}
```

### 3. Build and Run the DAG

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

This builds and executes the following DAG:

```
FetchOrder   FetchUser      ← parallel (no mutual dependency)
        \     /
      CalcDiscount           ← waits for both
           |
       BuildResult
```

## Examples

Runnable end-to-end examples are in the `dag-flow-examples` module. They cover e-commerce pricing, API orchestration with fallback/timeout, batch processing, Resilience4j/Sentinel/Spring Cloud Circuit Breaker resilience, virtual thread benchmarking, Spring bean integration, and Spring Boot replay.

```bash
# Run all examples
./gradlew :dag-flow-examples:run

# Run the Spring Boot replay test
./gradlew :dag-flow-examples:test
```

See [dag-flow-examples/README.md](dag-flow-examples/README.md) for a complete list of example classes and individual run commands.

## Architecture

### Command Hierarchy

```
DagFlowCommand<C, R>                  // Base: R run(C context)
├── SyncCommand<C, R>                  // Runs on dedicated sync thread pool
├── AsyncCommand<C, R>                 // Runs on I/O thread pool
├── CalcCommand<C, R>                  // Runs on CPU thread pool
│   ├── FunctionCommand                // Lambda Function<C, R> wrapper
│   └── ConsumerCommand                // Lambda Consumer<C> wrapper
└── BatchCommand<C, P, R>              // Fan-out per param → Map<P, R> (ALL/ANY/atLeast)

Extensions (SyncCommand-based):
├── Resilience4jCommand                // dag-flow-resilience4j: Resilience4j decorator wrapper
├── SentinelCommand                    // dag-flow-sentinel: Sentinel resource wrapper
└── SpringCloudCircuitBreakerCommand     // dag-flow-spring-cloud-circuitbreaker: Spring Cloud Circuit Breaker wrapper
```

### Core Components

| Component | Description |
|---|---|
| `JobBuilder<C>` | Fluent API for DAG construction and node registration (extensible) |
| `JobRunner<C>` | `CompletableFuture`-based execution engine with result retrieval |
| `DagFlowContext` | Abstract context — subclass to carry request data and access upstream results by class or node name |
| `DagNode` | Runtime node wrapping a command with its future and dependencies |
| `DagNodeCheck` | DFS-based cycle detection, runs before execution |
| `DagFlowDefaultExecutor` | Default thread pool configuration for async and calc nodes |
| `DagFlowTracing` | OpenTelemetry tracing utility — root, node, and batch-item spans |
| `DagFlowReplay` | Immutable execution record with per-node timing data |
| `DagFlowReplayPrinter` | Text-based Gantt chart and waterfall timeline renderer |

### Default Thread Pools

| Pool | Core | Max | Queue | Use Case |
|---|---|---|---|---|
| **Async (I/O)** | CPU × 8 | CPU × 8 | Unbounded | Network calls, DB queries, file I/O |
| **Calc (CPU)** | CPU + 1 | CPU + 1 | Unbounded | Computation, transformation, aggregation |

Pools are created on first use with daemon threads that retire after 60s idle; the I/O pool starts at full core size so I/O nodes do not queue behind a small core pool. Queues are unbounded: overload is absorbed as queued work and memory rather than rejected, so a large batch does not fail with `RejectedExecutionException`. For explicit backpressure, supply a bounded pool through `DagFlowExecutor.custom(...)`. When a bounded pool rejects a node submission, a configured `fallback(context, cause)` is invoked instead of failing the node; otherwise the node fails with `RejectedExecutionException`.

## Advanced Usage

### Auto-Naming

When you use `node(Class)` without an explicit name, dag-flow auto-generates a name using the pattern `className#0`, `className#1`, etc.:

```java
try (JobBuilder<OrderContext> builder = new JobBuilder<OrderContext>()) {
    builder
            .node(FetchOrder.class)       // auto-named "fetchOrder#0"
            .node(FetchOrder.class)       // auto-named "fetchOrder#1"
            .node(CalcDiscount.class)     // auto-named "calcDiscount#0"
            .run(context);
}
```

Lambda nodes use the prefix `node`: `node#0`, `node#1`, ...

You can also provide an explicit name:

```java
builder.node("myCustomName", FetchOrder.class);
```

### Retrieving Results by Name

Results can be fetched by node class or by node name. Auto-named nodes use the generated name (`fetchOrder#0`, `node#1`, etc.), and explicitly named nodes use the provided name.

```java
try (JobBuilder<OrderContext> builder = new JobBuilder<OrderContext>()) {
    JobRunner<OrderContext> runner = builder
            .node("fetchOrder", FetchOrder.class)
            .node("calcDiscount", CalcDiscount.class).depend("fetchOrder")
            .run(context);

    // By class
    Order order = runner.getResult(FetchOrder.class);
    Order orderFromContext = context.getResult(FetchOrder.class);

    // By name
    Order orderByName = runner.getResult("fetchOrder");
    Order orderByNameFromContext = context.getResult("fetchOrder");
}
```

Both `JobRunner` and `DagFlowContext` provide `getResult(Class)` and `getResult(String)`, so named or auto-named nodes can be retrieved without a class reference.

### Lambda Nodes

For lightweight logic, skip creating a class:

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

### Batch Command

Fan-out a set of parameters into parallel sub-tasks:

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

// Result is Map<Long, String>
Map<Long, String> results = runner.getResult(BatchFetch.class);
```

#### Batch Execution Strategies

By default, `BatchCommand` waits for **all** sub-tasks to complete. Override `batchStrategy()` to change this:

| Strategy | Description |
|---|---|
| `BatchStrategy.ALL` | Wait for all sub-tasks (default) |
| `BatchStrategy.ANY` | Return as soon as **1** sub-task completes; cancel the rest |
| `BatchStrategy.atLeast(n)` | Return as soon as **n** sub-tasks succeed; cancel the rest |
| `BatchStrategy.PARTIAL` | Wait for all sub-tasks to finish and return the map of **successful** items (ignoring failed ones). If a non-empty batch has zero successes, the node fails (or runs its fallback). An empty batch returns an empty map. |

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
        return BatchStrategy.ANY;             // first result wins
        // return BatchStrategy.atLeast(3);   // wait for at least 3
    }
}
```

#### Batch Concurrency Limit (`maxConcurrency`)

Large batches on virtual threads or unbounded pools otherwise submit every item at once. Bound concurrent in-flight items with `.maxConcurrency(n)`:

```java
builder.node("recall", recallBatch).maxConcurrency(20);   // at most 20 logical items in flight
```

Items that have not started are never dispatched once `ANY`/`atLeast(n)` completes, on timeout or on cancellation. `ALL` stops dispatching remaining items on its first final item failure and cancels submitted work before returning the error or invoking fallback.

`maxConcurrency` limits logical in-flight items, including their retries. If a timed-out client ignores interruption, the old physical call may overlap its retry, so downstream request concurrency can exceed that logical limit. Set client-level request deadlines and use a client bulkhead when a strict physical request limit is required.

#### Batch Executor

`BatchCommand` can override `executor()` to run sub-tasks on a custom executor. Returning `null` (the default) uses the DAG's async executor.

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

### In-Class Dependency Declaration

Commands can declare their own dependencies:

```java
public class CalcDiscount implements CalcCommand<OrderContext, BigDecimal> {
    @Override
    public Class<? extends DagFlowCommand<OrderContext, ?>> dependNode() {
        return FetchOrder.class;
    }

    @Override
    public BigDecimal run(OrderContext context) { ... }
}

// No need to call .depend() in the builder
try (JobBuilder<OrderContext> builder = new JobBuilder<OrderContext>()) {
    builder
            .node(CalcDiscount.class)      // auto-resolves dependency on FetchOrder
            .run(context);
}
```

### Resilience4j Integration

Use `dag-flow-resilience4j` module to add fault tolerance to DAG nodes:

```java
// Add dependency: implementation 'com.lesofn:dag-flow-resilience4j:1.0-SNAPSHOT'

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

Supported decorators: `CircuitBreaker`, `Retry`, `Bulkhead`, `RateLimiter`, `TimeLimiter` — can be combined freely.

### Alibaba Sentinel Integration

Use `dag-flow-sentinel` to protect DAG nodes with Sentinel rules (flow control, degrade, hot-param, etc.):

```java
// Add dependency: implementation 'com.lesofn:dag-flow-sentinel:1.0-SNAPSHOT'

import com.alibaba.csp.sentinel.slots.block.RuleConstant;
import com.alibaba.csp.sentinel.slots.block.flow.FlowRule;
import com.alibaba.csp.sentinel.slots.block.flow.FlowRuleManager;

FlowRule rule = new FlowRule();
rule.setResource("myResource");
rule.setGrade(RuleConstant.FLOW_GRADE_QPS);
rule.setCount(100);   // 100 QPS limit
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

The fallback is invoked when Sentinel blocks the call (`BlockException`) or the business function fails.

### Spring Cloud Circuit Breaker Integration

Use `dag-flow-spring-cloud-circuitbreaker` to wrap nodes with any Spring Cloud Circuit Breaker implementation (e.g. Resilience4j):

```java
// Add dependency: implementation 'com.lesofn:dag-flow-spring-cloud-circuitbreaker:1.0-SNAPSHOT'

CircuitBreakerFactory<?, ?> factory = ...; // injected or created manually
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

Works with any `org.springframework.cloud.client.circuitbreaker.CircuitBreaker` implementation.

### Spring Boot Starter

Add `dag-flow-spring-boot-starter` to auto-configure the dag-flow engine in Spring Boot applications:

```groovy
// build.gradle
implementation 'com.lesofn:dag-flow-spring-boot-starter:1.0-SNAPSHOT'
```

Once installed, `SpringContextHolder` is auto-registered and `dependSpringBean()` works out of the box — no manual configuration needed:

```java
// Spring beans that implement DagFlowCommand can be used as DAG nodes
@Component
public class OrderService implements AsyncCommand<OrderContext, Order> {
    @Autowired
    private OrderRepository orderRepository;

    @Override
    public Order run(OrderContext context) {
        return orderRepository.findById(context.getOrderId());
    }
}

// Reference Spring beans by name in DAG construction
try (JobBuilder<OrderContext> builder = new JobBuilder<OrderContext>()) {
    builder
            .node(CalcDiscount.class)
            .dependSpringBean("orderService")   // resolved from Spring ApplicationContext
            .run(context);
}
```

Configuration via `application.properties` / `application.yml`:

```properties
# Disable dag-flow auto-configuration (default: true)
dagflow.enabled=false
```

### Virtual Threads (Java 21+)

Enable virtual threads for all non-sync nodes with a single call:

```java
try (JobBuilder<MyContext> builder = new JobBuilder<MyContext>()) {
    JobRunner<MyContext> runner = builder
            .useVirtualThreads()                   // enable virtual threads
            .node(FetchOrder.class)                // AsyncCommand → virtual thread
            .node(FetchUser.class)                 // AsyncCommand → virtual thread
            .node(CalcDiscount.class).depend(FetchOrder.class, FetchUser.class)
            .run(context);
}
```

- `SyncCommand` — still runs on the dedicated sync thread pool
- `AsyncCommand` / `CalcCommand` — runs on virtual threads instead of platform thread pools
- Without `useVirtualThreads()`, the traditional I/O and CPU thread pools are used (default behavior)

### OpenTelemetry Tracing

dag-flow automatically creates distributed tracing spans for every DAG execution. When `opentelemetry-api` is on the classpath:

- A **root span** (`dagflow.run`) is created per DAG execution with a `dagflow.node.count` attribute
- Each **node** gets a child span (`dagflow.node.<name>`) with `dagflow.node.name` and `dagflow.node.type` attributes
- Each **batch sub-task** gets its own child span (`dagflow.batch.<name>`) with the `dagflow.batch.param` attribute

When no OpenTelemetry SDK is configured, all tracing operations are **no-op** with zero overhead.

```java
// Option 1: Use GlobalOpenTelemetry (default — zero configuration needed)
// Just configure OpenTelemetry SDK globally as usual

// Option 2: Provide a custom instance
DagFlowTracing.setOpenTelemetry(myOpenTelemetrySdk);

// Then run the DAG as normal — spans are created automatically
try (JobBuilder<MyContext> builder = new JobBuilder<MyContext>()) {
    builder
            .node(FetchOrder.class)
            .node(CalcDiscount.class).depend(FetchOrder.class)
            .run(context);

    // Reset to GlobalOpenTelemetry
    DagFlowTracing.setOpenTelemetry(null);
}
```

Spring Boot configuration:

```properties
# Disable tracing (default: true)
dagflow.tracing-enabled=false
```

### Replay Profiling

Enable execution profiling to record per-node timing data. After execution, print text-based Gantt charts or waterfall timelines:

```java
try (JobBuilder<MyContext> builder = new JobBuilder<MyContext>()) {
    JobRunner<MyContext> runner = builder
            .enableReplay()                           // enable profiling
            .node(FetchOrder.class)
            .node(FetchUser.class)
            .node(CalcDiscount.class).depend(FetchOrder.class, FetchUser.class)
            .node(BuildResult.class).depend(CalcDiscount.class)
            .run(context);

    // Get the replay record
    DagFlowReplay replay = runner.getReplayRecord();

    // Print text-based Gantt chart
    System.out.println(replay.toGantt());

    // Print Chrome DevTools-style waterfall timeline
    System.out.println(replay.toTimeline());
}
```

Example Gantt chart output:

```
DAG Execution [4 nodes, 250ms, SUCCESS]  14:30:05.123
──────────────────────────────────────────────────────────────
FetchOrder   |████████████                                  |   0- 120ms [Async]
FetchUser    |██████                                        |   0-  60ms [Async]
CalcDiscount |            ██████████████                    | 120- 220ms [Calc]
BuildResult  |                          ████                | 220- 250ms [Sync]
──────────────────────────────────────────────────────────────
```

Example waterfall timeline output:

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

**Spring Boot web UI:** When using `dag-flow-spring-boot-starter`, enable the replay web endpoint:

```properties
# application.properties
dagflow.replay-enabled=true
dagflow.replay-cache-size=100   # LRU cache: keep last N executions (default: 100)
```

Then visit `http://localhost:8080/dagflow/replay` for an interactive HTML waterfall visualization.

| Endpoint | Description |
|---|---|
| `GET /dagflow/replay` | HTML list of cached execution records |
| `GET /dagflow/replay/{id}` | HTML detail with waterfall chart |
| `GET /dagflow/replay/{id}/text` | Plain text Gantt + timeline |
| `GET /dagflow/replay/api` | JSON list |
| `GET /dagflow/replay/api/{id}` | JSON detail |

### Custom Executor

Override the default thread pool for specific nodes:

```java
// Per-node override in the command class
public class CustomJob implements AsyncCommand<MyContext, String> {
    @Override
    public Executor executor() {
        return myCustomExecutor;
    }
    // ...
}

// BatchCommand can override the executor for its sub-tasks
public class CustomBatch implements BatchCommand<MyContext, Long, String> {
    @Override
    public Executor executor() {
        return myCustomExecutor;
    }
    // ...
}

// Or pass executor to lambda nodes
builder.node("custom", myFunction, myExecutor);
```

### Timeout Control

dag-flow supports both per-node and DAG-level timeouts to prevent blocking executions from hanging indefinitely.

#### Node-Level Timeout (Builder)

```java
try (JobBuilder<OrderContext> builder = new JobBuilder<OrderContext>()) {
    builder
            .node(FetchOrder.class).timeout(Duration.ofSeconds(3))   // 3s timeout for this node
            .node(CalcDiscount.class).depend(FetchOrder.class)
            .run(context);
}
```

#### Node-Level Timeout (Command Declaration)

Commands can declare their own timeout by overriding the `timeout()` method:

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

Builder-set timeout takes priority over command-declared timeout.

#### DAG-Level Timeout

```java
try (JobBuilder<OrderContext> builder = new JobBuilder<OrderContext>()) {
    builder
            .node(FetchOrder.class)
            .node(CalcDiscount.class).depend(FetchOrder.class)
            .dagTimeout(Duration.ofSeconds(10))   // entire DAG must finish in 10s
            .run(context);
}
```

A node timeout interrupts work and invokes a configured fallback. Without fallback it fails with TimeoutException, propagated by run() as ExecutionException. DAG timeout cancels remaining nodes.

### Lightweight Retry

Built-in per-node retry in the core module — no external dependencies required:

```java
try (JobBuilder<OrderContext> builder = new JobBuilder<OrderContext>()) {
    builder
            .node(FetchOrder.class).retry(3, Duration.ofMillis(100))   // 3 retries, 100ms delay
            .node(CalcDiscount.class).depend(FetchOrder.class)
            .run(context);
}
```

- On failure, the node retries up to `maxRetries` times with the specified delay between attempts
- After all retries are exhausted, the exception propagates (or fallback is invoked if configured)
- Retry is per-node; each node's retry policy is independent
- For batch commands, each batch item is retried independently

### Conditional Execution

Use `dependIf()` and `dependIfNot()` to create dynamic DAGs where branches are selected at runtime based on upstream results:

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
              BuildResult       ← gets non-null result from the executed branch
```

- `dependIf(dep, predicate)` — add dependency and execute only if predicate returns `true`
- `dependIfNot(dep, predicate)` — add dependency and execute only if predicate returns `false`
- Skipped nodes complete with `null` result; downstream nodes still trigger
- The condition predicate is evaluated after all dependencies complete, so `ctx.getResult()` is safe to call

### Fallback / Default Values

Commands can define a `fallback()` method to return a degraded result when execution fails:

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

- When a node fails (after all retries if retry is configured), times out, or is rejected by a bounded executor, `fallback(context, cause)` is invoked
- If fallback succeeds, the node completes normally with the fallback result
- Downstream nodes see the fallback result as a normal result
- If fallback itself throws, the exception propagates as usual
- `hasFallback()` must return `true` to activate the fallback mechanism
- Fallback starts at most once per node and also covers batch item failures, rejected batch items and `batchParam` errors. Timeout, rejection, stage and supervised-attempt fallbacks run on a virtual thread; ordinary unsupervised failure fallbacks run on the node's execution thread. Because virtual-thread fallbacks are not bounded by the node pool's thread count, protect the backup service with a `Bulkhead` or semaphore inside the fallback when many nodes degrade at once (the overall DAG remains bounded by `dagTimeout`).

**Combining retry + fallback:**

```java
try (JobBuilder<OrderContext> builder = new JobBuilder<OrderContext>()) {
    builder
            .node(FetchOrder.class).retry(2, Duration.ofMillis(100))   // retry 2 times, then fallback
            .run(context);
}
```


### Per-Attempt Timeout

`timeout(Duration)` bounds the entire node execution across all attempts. `attemptTimeout(Duration)` bounds **each individual attempt**, enabling "hung call -> interrupt -> retry" behavior:

```java
try (JobBuilder<MyContext> builder = new JobBuilder<MyContext>()) {
    builder.node("llm", llmCall)
           .attemptTimeout(Duration.ofSeconds(3))   // one attempt may take at most 3s
           .retry(2, Duration.ofMillis(200))         // up to 2 retries after timeout or other retryable failures
           .run(context);
}
```

- A command can also declare `default Duration attemptTimeout()`; builder `.attemptTimeout(...)` overrides it.
- When an attempt times out, the attempt fails with `java.util.concurrent.TimeoutException`, its running thread is interrupted, and the normal retry / `retryWhen` / fallback policy is applied. Other attempts are unaffected.
- Supervised attempts execute on the node’s configured executor, preserving its thread type and concurrency limit. A timed-out call that ignores interruption continues occupying its worker; retries need available workers. Configure the client’s own request deadline and a node or DAG timeout to bound the overall request.
- Node-level `timeout(...)` and `dagTimeout(...)` still cap the total execution budget. Cancellation and node timeout also cancel in-flight attempt waits immediately.

### Optional Dependencies

Use `dependOptional` for non-critical upstream enrichment (e.g. recommendation profile that may be down):

```java
builder.node("profile", profileFetch)
       .node("rank", rankCompute).depend("mainInput").dependOptional("profile")
       .run(context);
```

`dependOptional` has `String...` (node name) and `Class...` overloads:

- Ordering is preserved: `rank` waits until all required and optional dependencies have **finished** (normally, exceptionally, timed out or cancelled).
- If `profile` fails, times out or is cancelled without a successful fallback, `rank` still runs and `context.getResult("profile")` returns `null` (`runner.getResult("profile")` also returns `null`). If `profile` succeeds or recovers via its own fallback, `rank` receives that value.
- Required dependencies still propagate failure normally: if a required dependency fails, the node does not execute and the DAG fails.
- Failures in an optional subtree do not fail the DAG completion barrier or trigger `failFast(true)` cancellation of unrelated nodes. Output nodes and their required ancestors remain mandatory. When the same edge is declared required and optional, required wins in either declaration order.
- Optional edges participate in cycle detection. Use `tryGetResult`/`getResultOrDefault` when reading results outside `run()` if needed.

### Context Propagation (MDC and ThreadLocal)

By default, code running on node, retry or fallback threads cannot read the caller's `ThreadLocal` or logging `MDC`. Configure a `ContextPropagator` on the builder:

```java
import com.lesofn.dagflow.context.ContextPropagator;
import org.slf4j.MDC;

builder.contextPropagator(ContextPropagator.mdc())                       // SLF4J MDC built-in
       .node("fetch", ...).run(ctx);

// Combine MDC with custom business ThreadLocals:
ContextPropagator propagator = ContextPropagator.combine(
        ContextPropagator.mdc(),
        ContextPropagator.of(TenantContextHolder.TENANT));
```

- Built-ins: `MdcContextPropagator` (via `ContextPropagator.mdc()`, or `new MdcContextPropagator()`), `ThreadLocalContextPropagator` (`ContextPropagator.of(threadLocal)` or `new ThreadLocalContextPropagator<>(holder, copier)` for mutable values), and `ContextPropagator.combine(...)`. Implement `ContextPropagator` yourself to integrate other context carriers (e.g. custom trace scopes).
- Snapshot is captured **once per run** on the thread calling `JobBuilder.run(context)` — so dependent nodes triggered by upstream worker threads still see the original request's MDC/traceId. (The ThreadLocal `copier` detaches the captured snapshot and creates a fresh copy for each unit of work; custom propagators should isolate mutable values inside `wrap`.)
- Applied to condition predicates, all node attempts, retries, batch items, timeout callbacks and fallbacks. Each worker thread's previous context is restored in `finally` after the unit of work finishes, so pooled threads do not leak context to later tasks. When propagating MDC at runtime, ensure an MDC-capable SLF4J binding (e.g. Logback or Log4j2 SLF4J2 binding) is on the classpath; `slf4j-api` is exposed transitively by `dag-flow-core`.

### Node Listeners and Degradation / Retry Observability

Attach one or more `DagFlowListener`s with `builder.listener(...)`. Each node emits four event types via `onEvent(DagFlowEvent event)`:

| Event type | When | Key fields on `DagFlowEvent` |
|---|---|---|
| `START` | Node execution starts (once; skipped nodes do not emit `START`) | `attempt=1`, `nodeName`, `nodeType`, `threadName` |
| `RETRY` | An attempt failed and a retry is scheduled | `attempt` = upcoming 1-based attempt, `retryCount`, `error` = triggering failure |
| `FALLBACK` | Fallback has been claimed (after retries exhausted, timeout, batch failure or rejection) | `error` = cause (`TimeoutException` on timeout), `attempt` = attempts started so far |
| `END` | Node reached its terminal outcome (guaranteed published before `run()` returns) | `state` (`NodeState`), `degraded`, `attempt` (attempts started), `retryCount`, `durationMs`, `error` |

- Listeners are also notified for skipped nodes (`END` with `state == SKIPPED`). Callbacks receive the captured caller context, including END notifications caused by cancellation from another thread. Exceptions thrown by a listener are logged and never interrupt DAG execution or other listeners.
- Build metrics, structured logs or alerting on this single interface, e.g. track `FALLBACK`/`degraded` rates and retry rates per node name. Keep callbacks fast: the framework waits for terminal notifications before returning the associated run, so slow listeners delay their own request. Timers dispatch timeout, retry and DAG cancellation triggers to a shared cached pool of daemon platform threads, independent of virtual-thread carriers. Those workers expire after 60 seconds idle. Many simultaneous timeouts with blocking listeners can temporarily create many platform threads.
- **Replay:** `NodeReplayRecord` now exposes `getAttemptCount()`, `getRetryCount()` and `isDegraded()`. Nodes that succeeded via fallback show `degraded = true` (and `[..., DEGRADED]` in `toGantt()`/`toTimeline()`); a node timeout followed by successful fallback still keeps `state = TIMEOUT` alongside `degraded = true`. Fallback execution details are visible even when replay is off via the listener.
- **OpenTelemetry tracing:** node spans carry `dagflow.attempt.count`, `dagflow.retry.count` and `dagflow.degraded` (when degraded) attributes, plus `dagflow.retry` and `dagflow.fallback` span events (the fallback cause is also recorded as an exception event). A node that degrades via fallback keeps its served status (`OK` for normal-result fallback, `ERROR` for timeout fallback) while `dagflow.degraded` and `dagflow.fallback` make degraded traffic queryable.

### Nonblocking clients and typed references

Use `CompletionStageCommand<C, R>` when a client already returns a `CompletionStage<R>`, or register a function with `stageNode`. The engine waits for the stage's **value** before starting dependents, and releases the invoking executor worker while the stage is pending.

```java
NodeRef<String> profile = NodeRef.of("profile", String.class);
builder.stageNode(profile, ctx -> httpClient.fetchProfile(ctx))
       .node("useProfile", (Function<MyContext, String>) ctx -> ctx.getResult(profile))
       .depend(profile);
String value = builder.run(context).getResult(profile);
```

`NodeRef<R>` carries the name and result class through registration, dependencies and result lookup. A reference with a different result class is rejected when declaring typed dependencies, and served values are checked against the registered class. Use boxed classes for scalar results; collection element types remain subject to Java's type erasure.

Stages participate in retry, fallback, attempt timeout, node timeout and cancellation. The engine cancels the original stage when it implements `Future`; otherwise it cancels `toCompletableFuture()`. Cancellation propagation depends on the client adapter. The `runAsync` method should promptly return its stage; configure deadlines on the actual client too.

### Validation, graph export and nested runs

Call `builder.validate()` before accepting requests to detect cycles, missing graph dependencies, invalid timeout configuration and batch concurrency applied to non-batch commands. It starts no commands or executor workers. `builder.describe()` returns an immutable graph; `builder.toMermaid()` exports it with required arrows and dotted optional edges. Generated IDs keep user node names separate from Mermaid syntax.

An inner synchronous `run()` can share its enclosing platform executor when either the inner or enclosing run has a `dagTimeout` (the legacy builder-wide timeout also counts). The framework logs this pool-starvation warning once per `DagFlowExecutor`. Without either DAG deadline, that shared-platform nesting is rejected. Use separate executors when inner work must make progress independently; virtual threads remain appropriate for cooperative I/O. External pools used directly by commands still require application-level ownership and nesting discipline.

### Bounded backoff

```java
builder.node("remote", remoteCall)
       .retry(3, RetryBackoff.exponential(Duration.ofMillis(100), Duration.ofSeconds(2), 0.3));
```

The initial delay grows exponentially, is capped at the configured maximum, and receives symmetric random jitter (here ±30%). The delay is capped again after jitter. A predicate can be supplied as a third argument to select retryable exceptions. The existing fixed-delay and boolean exponential overloads remain available.

### Automatic replay and Spring-owned executors

For plain Java, `builder.replaySink(sink)` enables replay and sends one completed record to the sink before `run()` returns or throws, including errors handled with `IGNORE`. Sink failures are logged without changing the DAG result.

For Spring, inject `DagFlowJobBuilderFactory` and use `factory.<MyContext>newBuilder()`. It attaches listener beans, a supplied `ContextPropagator`, the Spring-owned shared executor and the replay sink. Closing an individual builder cancels only its own runs; closing the application context shuts down the shared executor and cancels unfinished runs.

```yaml
dagflow:
  replay-enabled: true
  replay-auto-save: true
  context-propagation-enabled: true  # built-in MDC; custom propagator beans take precedence
  executor:
    virtual-threads: false
    async-threads: 16
    calc-threads: 4
    sync-threads: 2
    queue-capacity: 100             # 0 means unbounded; applies to platform pools
```

Factory-created builders may call another factory-created service on the shared platform pool when either run has a DAG deadline; for example configure `factory.<MyContext>newBuilder().dagTimeout(Duration.ofSeconds(2))` on the outer service.

A custom `DagFlowExecutor` bean takes precedence. With `virtual-threads=true`, async/calculation work uses virtual threads and the platform pool sizes and queue capacity above are unused. `replay-auto-save=false` records factory-created runs without storing them. Direct `new JobBuilder<>()` instances use their own configuration.

### Spring AI integration

`SpringAiOrchestrationExample` uses Spring AI 2.0.4 streaming models through `CompletionStageCommand`, with two retrieval sources, merged input, per-attempt deadline and a backup model. Run `./gradlew :dag-flow-examples:runSpringAi` after setting `DAGFLOW_AI_BASE_URL` (including `/v1`), `DAGFLOW_AI_API_KEY`, `DAGFLOW_AI_PRIMARY_MODEL` and `DAGFLOW_AI_BACKUP_MODEL`. It is opt-in and is excluded from the all-examples runner.

The integration test uses the real Spring AI HTTP streaming client against a local server: the primary stream never finishes, its subscription is cancelled on timeout, and the backup supplies the answer. Live provider cancellation, billing and token accounting need validation with the deployment's provider; applications can record usage through Spring AI observations and DAG listeners.

## Project Structure

```
dag-flow/
├── dag-flow-core/                           # Core module
│   └── src/main/java/com/lesofn/dagflow/
│       ├── JobBuilder.java                  # Fluent DAG construction (extensible)
│       ├── JobRunner.java                   # CompletableFuture execution engine
│       ├── api/
│       │   ├── DagFlowCommand.java          # Base command interface
│       │   ├── SyncCommand.java             # Synchronous command
│       │   ├── AsyncCommand.java            # Async (I/O) command
│       │   ├── CalcCommand.java             # CPU-bound command
│       │   ├── BatchCommand.java            # Batch fan-out command
│       │   ├── BatchStrategy.java           # Batch strategies: ALL, ANY, atLeast(N)
│       │   ├── context/                     # Context & injection interfaces
│       │   ├── depend/                      # Dependency declaration interface
│       │   └── function/                    # Lambda wrappers
│       ├── exception/                       # DagFlowBuildException, CycleException, etc.
│       ├── executor/                        # Default thread pool configuration
│       ├── model/                           # DagNode, DagNodeCheck, DagNodeFactory
│       ├── replay/                          # Replay profiling (DagFlowReplay, Printer)
│       ├── tracing/                         # OpenTelemetry tracing (DagFlowTracing)
│       └── spring/                          # Optional Spring integration
├── dag-flow-resilience4j/                   # Resilience4j extension module
│   └── src/main/java/com/lesofn/dagflow/resilience4j/
│       ├── Resilience4jCommand.java         # Resilience4j decorator wrapper
│       └── Resilience4jJobBuilder.java      # Builder with addResilience4jNode()
├── dag-flow-sentinel/                       # Alibaba Sentinel extension module
│   └── src/main/java/com/lesofn/dagflow/sentinel/
│       ├── SentinelCommand.java             # Sentinel resource wrapper
│       └── SentinelJobBuilder.java          # Builder with addSentinelNode()
├── dag-flow-spring-cloud-circuitbreaker/    # Spring Cloud Circuit Breaker extension module
│   └── src/main/java/com/lesofn/dagflow/springcloud/circuitbreaker/
│       ├── SpringCloudCircuitBreakerCommand.java   # Circuit breaker wrapper
│       └── SpringCloudCircuitBreakerJobBuilder.java # Builder with addCircuitBreakerNode()
└── dag-flow-spring-boot-starter/            # Spring Boot 4 auto-configuration starter
    └── src/main/java/com/lesofn/dagflow/spring/boot/
        ├── autoconfigure/
        │   ├── DagFlowAutoConfiguration.java    # Auto-registers SpringContextHolder + replay beans
        │   └── DagFlowProperties.java           # dagflow.enabled, replay-enabled, etc.
        └── replay/
            ├── DagFlowReplayStore.java          # LRU cache for execution records
            └── DagFlowReplayController.java     # Web endpoint (/dagflow/replay)
```

## Performance Benchmark

Platform thread pool vs Virtual threads comparison (Java 21, 8 vCPU):

| Scenario | Platform Threads | Virtual Threads | Speedup |
|---|---|---|---|
| 10 Parallel I/O (100ms each) | 200.97 ms | 101.24 ms | **1.99x** |
| 50 Parallel I/O (50ms each) | 302.88 ms | 58.43 ms | **5.18x** |
| 100 Parallel I/O (20ms each) | 222.91 ms | 26.19 ms | **8.51x** |
| 8 Parallel CPU Nodes | 4.65 ms | 4.47 ms | 1.04x |
| Mixed DAG (5 I/O → CPU → I/O) | 102.71 ms | 102.53 ms | 1.00x |
| Multi-Layer DAG (3×10, 30ms) | 121.80 ms | 62.03 ms | **1.96x** |

**Key takeaways:**
- Virtual threads excel at **I/O-bound** workloads — up to **8.5x faster** with 100 concurrent blocking nodes
- Use a bounded platform pool for **CPU-bound** tasks: virtual threads share a limited number of carriers, and long computations can delay other virtual-thread work
- The more concurrent I/O nodes, the greater the advantage of virtual threads over fixed-size thread pools

Run benchmarks yourself:

```bash
./gradlew :dag-flow-core:benchmark    # Benchmarks only (excluded from default test)
```

## Build & Test

```bash
./gradlew build                                 # Build all modules
./gradlew test                                  # Run all tests (Spock + JUnit Platform)
./gradlew :dag-flow-core:test                  # Run core tests only
./gradlew :dag-flow-resilience4j:test          # Run Resilience4j tests only
./gradlew :dag-flow-sentinel:test             # Run Sentinel tests only
./gradlew :dag-flow-spring-cloud-circuitbreaker:test  # Run Spring Cloud Circuit Breaker tests only
./gradlew :dag-flow-spring-boot-starter:test   # Run Spring Boot Starter tests only
./gradlew :dag-flow-core:benchmark             # Run performance benchmarks
./gradlew clean build                           # Clean build
```

## Requirements

- **Java** 21+
- **Gradle** 9.5.1 (wrapper included)

## License

[Apache License 2.0](LICENSE)

## Execution lifecycle and ownership

Reuse a configured `JobBuilder` for concurrent requests and close it when the application stops, or use try-with-resources for one execution. Owned pools are created on first use and closed by the builder; a `DagFlowExecutor` supplied via `executor(...)` is caller-owned and may be shared by multiple builders, so the caller must close it (closing one builder never shuts down a shared pool). Default pools use unbounded queues, so excess submissions queue instead of being rejected; use a bounded caller-supplied pool when backpressure is required. Closing a builder cancels its in-flight runs, including those waiting for a retry, and shuts down its owned pools (all pools share one wait deadline) without affecting other builders' runs. When a work item runs on a caller-owned thread (same-thread executors or a saturated `CallerRunsPolicy` pool), cancellation may interrupt the running task, but the framework clears its own interrupt flag when the task finishes so later caller work is unaffected. Timeout fallbacks run on a virtual thread so they are not stuck behind a saturated pool, and are not limited by the node pool's thread count. Fallbacks and failed-attempt handling that run on virtual threads can still be delayed by busy carriers; avoid CPU-bound work on virtual threads. On Java 21, blocking inside `synchronized` can also pin carriers. Successful blocking attempts with `attemptTimeout` publish their result on the original worker. Rejection fallback applies only when the pool is still open (overload backpressure); running a builder after its pool is shut down fails with `RejectedExecutionException`.

Closing a shared `DagFlowExecutor` waits for its owned pools to finish within the shared deadline (5 seconds by default), then cancels all unfinished DAG runs registered with it, including retry waits and discarded queued work. Cancellation also runs if shutdown is interrupted. Caller-supplied pools remain open. New runs after executor shutdown starts fail with `RejectedExecutionException`.

DAG timeout starts before root submission. Timeout and cancellation prevent further dependent nodes and retries from starting and interrupt submitted work. `BatchStrategy.ANY` and `AT_LEAST_N` interrupt remaining items after the required successes. Interruption is cooperative: configure request deadlines on clients that do not respond to interruption. Node timeout invokes the configured fallback; the replay state remains `TIMEOUT` and its span records an error, even if fallback returns a value. `failFast(true)` cancels other nodes on failure; the default waits for all nodes.

`retry(count, delay, failure -> failure instanceof IOException, true)` filters retryable failures and uses exponential backoff. JVM `Error` is never retried or passed to fallback. Retry timing uses the scheduler; execution and trace context return to the original executor. Repeated conditional dependencies are combined with AND. Class result lookup returns the first registered node; use names to distinguish multiple instances.

`DynamicDag` shares the execution engine and configuration of `JobBuilder`, including replay, timeout, retry and error handling. Its `addNode`, `funcNode` and `consumerNode` methods require named dependencies to exist and reject duplicate names.

Replay remains available through `context.getReplayRecord()` after `run` throws. Builders created by the starter’s `DagFlowJobBuilderFactory` automatically record and store replays when `dagflow.replay-enabled=true`. Directly constructed builders can opt in with `replaySink(store::put)` or manually store records from an `enableReplay()` execution. Protect `/dagflow/replay/**` with application authentication and network access controls; records include node names, thread names and errors. Batch parameters are excluded from tracing by default.

## Publishing and reproducible builds

The documented coordinates are available only after publishing; this project does not claim a Maven Central release. Source JARs and license/project/SCM POM metadata are included. To build or publish an RC candidate, use `-PdagflowVersion=1.0.0-RC1`; the default remains `1.0-SNAPSHOT`. Run `./gradlew publish -PdagflowRepositoryUrl=https://your-repository.example/snapshots` with `DAGFLOW_REPOSITORY_USERNAME` and `DAGFLOW_REPOSITORY_PASSWORD`, or `./gradlew publishToMavenLocal` for local integration. The private repository URL and credentials are deployment configuration.

CI builds and tests on Java 21 and 25, runs the real benchmark task and examples, and checks Java style. Dependency versions are locked and Gradle's distribution checksum is verified. Regenerate locks for every module when upgrading dependencies:

```bash
./gradlew \
    :dag-flow-core:dependencies \
    :dag-flow-resilience4j:dependencies \
    :dag-flow-sentinel:dependencies \
    :dag-flow-spring-cloud-circuitbreaker:dependencies \
    :dag-flow-spring-boot-starter:dependencies \
    :dag-flow-examples:dependencies --write-locks
```

Review lock and verification metadata changes together with dependency upgrades. See [release notes](docs/release-notes.md) for integration changes.

The benchmark results above are historical measurements, not guarantees. Measure P95 latency, calls continuing after timeout and peak thread count in the intended workload. `AiOrchestrationExample` uses a fake model client to demonstrate retrieval, merging and timeout fallback without a model SDK. Long-lived agents, human approval and durable workflows remain outside this in-process DAG framework.

For multiple Spring contexts, bind each builder with `springContext(applicationContext)` before registering bean dependencies. The legacy static SpringContextHolder resolves the most recently injected context.

Generate verification metadata with a fresh `GRADLE_USER_HOME` when updating dependencies, so parent POMs and Gradle module files are included. Run the build with strict verification afterward and let CI validate the fresh-cache dependency graph.

## Randomized lifecycle verification

Run `./gradlew :dag-flow-core:stressTest -PdagflowStressIterations=2000 -PdagflowStressSeed=20261231`. This separate task generates seeded DAG structures combining optional edges, synchronous/asynchronous clients, partial batches, bounded/platform/virtual executors, retry, timeout and cancellation. It checks terminal replay records, one END per node, at most one fallback, event ordering and caller context/interrupt cleanup. The daily workflow runs both Java 21 and 25; failures include the seed and request index for reproduction.

See [roadmap implementation](docs/roadmap-implementation.md) for the capability mapping and deployment-dependent follow-up.
