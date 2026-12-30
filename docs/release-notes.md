# Release notes

## Unreleased

This update hardens DAG execution, cancellation, timeout fallback and shutdown, and makes extension dependencies available to applications at compile time.

### Integration changes

- A `DagFlowExecutor` passed to `JobBuilder.executor(...)` is caller-owned. Close it explicitly after use; closing one builder cancels its own runs without closing the shared executor.
- Default pools use unbounded queues. Overload consumes queue memory instead of rejecting submissions; supply a bounded executor when backpressure is required.
- `Resilience4jCommand`, `SentinelCommand` and `SpringCloudCircuitBreakerCommand` implement `AsyncCommand` and run on the I/O executor by default.
- Resilience4j decorator types and Sentinel rule types are compile-time transitive dependencies of their respective extensions. Applications can use the documented examples with only the extension dependency.
- Cancelling a run reports `ExecutionException` with a `CancellationException` cause, including with `failFast(true)`. The configured DAG error handler can return `IGNORE` to suppress it.

### Initial rollout

Start with a noncritical request path and configure `dagTimeout` to bound the whole execution. Observe P95 latency, calls that continue after timeout and framework thread counts. Configure request deadlines on clients that do not respond to interruption.
