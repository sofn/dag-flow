# Release notes

## Unreleased

### Roadmap capabilities and node lifecycle state machine

- Consolidated `DagNode` lifecycle decisions into one immutable outcome published through an `AtomicReference`, including cancellation, fallback completion and terminal recording.
- Context propagation: `JobBuilder.contextPropagator(...)` with `ContextPropagator.mdc()` / `MdcContextPropagator`, `ThreadLocalContextPropagator` and `ContextPropagator.combine(...)`. `slf4j-api` is now an `api` dependency of `dag-flow-core` so applications can use MDC directly. MDC at runtime still requires an MDC-capable SLF4J binding.
- Observability: `JobBuilder.listener(...)` registers `DagFlowListener` for `START`, `RETRY`, `FALLBACK` and `END` events. `DagFlowReplayCollector` is built on the same listener interface; `NodeReplayRecord` adds `getAttemptCount()`, `getRetryCount()` and `isDegraded()`. OpenTelemetry node spans add `dagflow.attempt.count`, `dagflow.retry.count`, `dagflow.degraded` attributes and `dagflow.retry` / `dagflow.fallback` events. Note: `recordCompletion` now ends the node span once after terminal/fallback completion instead of ending it early when timeout fires.
- Batch: `JobBuilder.maxConcurrency(int)` bounds concurrent batch items; `BatchStrategy.PARTIAL` returns successful items after all items finish (failing or falling back when a non-empty batch has zero successes).
- Per-attempt timeout: `JobBuilder.attemptTimeout(Duration)` and `DagFlowCommand.attemptTimeout()` bound each attempt; attempts with an attempt timeout stay on the configured node executor and fail with `TimeoutException` on timeout before retry/fallback handling. Node timeout and cancellation also cancel in-flight attempt waits.
- Optional dependencies: `JobBuilder.dependOptional(String...)` and `dependOptional(Class...)`. Failed/timed-out/cancelled optional dependency results resolve to `null`; optional-only failures are tolerated by the DAG barrier and `failFast(true)`. Optional edges still participate in cycle detection. `getResult` now returns `null` for failed optional dependencies.

- Nonblocking `CompletionStageCommand` / `stageNode` flatten client stages and release node-pool workers. Per-attempt deadlines preserve configured pool limits; non-cooperative calls retain their workers until they return.
- `NodeRef<R>` connects typed registration, dependencies and result lookup; `validate`, `describe` and `toMermaid` expose verified graph structure.
- `RetryBackoff` adds bounded exponential delay and jitter. Shared-platform nested runs are permitted with an inner or enclosing DAG deadline and a warning; unbounded nesting is rejected.
- `replaySink` persists completed runs; Spring `DagFlowJobBuilderFactory` attaches shared managed executors, context, listeners and automatic replay saving.
- Seeded randomized DAG tests run as a separate task and daily Java 21/25 workflow.
- Published libraries include source JARs and license/project/SCM POM metadata. `dagflowVersion` allows building an RC without changing the default snapshot version.
- Added an opt-in Spring AI streaming example with a local HTTP cancellation/backup integration test.

This update hardens DAG execution, cancellation, timeout fallback and shutdown, and makes extension dependencies available to applications at compile time.

### Integration changes

- A `DagFlowExecutor` passed to `JobBuilder.executor(...)` is caller-owned. Close it explicitly after use; closing one builder cancels its own runs without closing the shared executor.
- Default pools use unbounded queues. Overload consumes queue memory instead of rejecting submissions; supply a bounded executor when backpressure is required.
- `Resilience4jCommand`, `SentinelCommand` and `SpringCloudCircuitBreakerCommand` implement `AsyncCommand` and run on the I/O executor by default.
- Resilience4j decorator types and Sentinel rule types are compile-time transitive dependencies of their respective extensions. Applications can use the documented examples with only the extension dependency.
- Cancelling a run reports `ExecutionException` with a `CancellationException` cause, including with `failFast(true)`. The configured DAG error handler can return `IGNORE` to suppress it.

### Initial rollout

Start with a noncritical request path and configure `dagTimeout` to bound the whole execution. Observe P95 latency, calls that continue after timeout and framework thread counts. Configure request deadlines on clients that do not respond to interruption.

### PR #2 review fixes

- Node, attempt and retry timers, and the JVM-wide DAG timer, dispatch triggers to a shared cached daemon platform pool, independent of virtual-thread carriers and scheduler threads. Slow terminal listeners still delay their own request and can temporarily increase control thread counts during simultaneous timeouts.
- Tracing exceptions are logged and cannot suppress END events or successful results. Cancelling a node whose result is settling waits for its future and terminal replay publication.
- `ALL` batch strategy stops remaining dispatch after the first final item failure and applies fallback once. Logical batch limits require cooperative client deadlines to bound physical calls across retries.
- The Spring AI example uses Jackson BOM 2.21.10 consistently at compile time and runtime.
- Successful blocking attempts with `attemptTimeout` finish on their original worker; client-stage callbacks and failed-attempt handling retain their virtual-thread dispatch. Virtual-thread fallbacks and failure processing can still be delayed by busy carriers.
- Shared-platform nesting logs its starvation warning once per `DagFlowExecutor`, including concurrent requests.
