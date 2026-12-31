# Roadmap implementation

Based on the roadmap for `master` at `6e2508f`. This change implements the request-level execution capabilities and the supporting engineering work.

| Roadmap item | Implementation |
| --- | --- |
| P0 1: caller context | `ContextPropagator`, built-in MDC and typed ThreadLocal propagation, composed once per run and restored on workers. |
| P0 2: retry and degradation observation | `DagFlowListener` START/RETRY/FALLBACK/END events, replay attempt/retry/degraded fields and OpenTelemetry attributes/events. Applications derive metrics from listeners. |
| P0 3: batch limits and partial success | `maxConcurrency` holds an item slot across retries; `BatchStrategy.PARTIAL` returns successful items after settlement. A nonempty batch with no successes fails or falls back; JVM Error fails the batch. ALL stops dispatch on the first final item failure; logical limits need cooperative client deadlines to bound physical calls. |
| P0 4: per-attempt deadline | `attemptTimeout` supervises each attempt and cancels timed-out work, with retry and fallback. Blocking calls retain the configured node executor and its concurrency limit; non-cooperative timed-out work continues occupying its worker. |
| P0 5: optional dependencies | `dependOptional` preserves ordering and supplies null for failed optional results. Optional subtrees are excluded from the request failure barrier; required edges win duplicate declarations. |
| P1 6: automatic replay save | `replaySink` receives complete records for success, error, IGNORE and cancellation; starter factory automatically attaches the in-memory store. |
| P1 7: Spring executor lifecycle | `DagFlowJobBuilderFactory` uses a managed shared `DagFlowExecutor`, configurable platform pool sizes/queue or virtual threads. Context shutdown closes it and cancels unfinished runs. |
| P1 8: asynchronous clients | `CompletionStageCommand` and `stageNode` flatten results without retaining workers, and cancel original client futures where supported. |
| P1 9: early validation and export | `validate`, immutable `DagGraph` from `describe`, and escaped Mermaid graphs including optional edges. |
| P1 10: bounded/jittered retries | `RetryBackoff` supports capped exponential growth and bounded symmetric jitter. |
| P1 11: typed results | `NodeRef<R>` for registration, dependencies and result lookup, with runtime validation of served result classes. |
| P1 12: nested DAG safety | Shared-platform nested runs require an inner or enclosing DAG deadline and log a warning once per executor; documentation explains pool starvation, separate executors and virtual I/O. |
| Atomic node outcome | Lifecycle transitions use one immutable outcome in an `AtomicReference`, including completion/fallback/cancellation ownership and recording. |
| Periodic randomized checks | Seeded generated structures and execution modes in `stressTest`, with a daily Java 21/25 workflow and manual seed/iteration inputs. |
| Publication artifacts | Source JARs, POM license/URL/SCM/developer metadata, and configurable `dagflowVersion` for local RC builds. |
| Spring AI example | Opt-in Spring AI streaming model calls with merged retrieval and backup, plus a real HTTP client test against a local stream that must be cancelled. |

## Verification entry points

```bash
./gradlew clean build :dag-flow-core:benchmark :dag-flow-examples:run
./gradlew clean build :dag-flow-core:benchmark :dag-flow-examples:run -PdagflowJavaVersion=25
./gradlew :dag-flow-core:stressTest -PdagflowStressIterations=2000 -PdagflowStressSeed=20261231
./gradlew :dag-flow-examples:runRoadmapP0
./gradlew :dag-flow-examples:test --tests '*SpringAiOrchestrationExampleTest'
./gradlew publishToMavenLocal -PdagflowVersion=1.0.0-RC1
```

## Deployment-dependent milestones

This PR provides the capabilities and reproducible checks. A company repository URL and credentials are needed to publish RC1 privately; no official tag or external release is created by the build. A week of scheduled runs, a real noncritical service rollout, additional maintainers and production acceptance remain operational milestones.

The Spring AI integration test validates local HTTP cancellation through the actual client adapter. Live-provider cancellation, request billing, token accounting and real retrieval service behavior must be measured with that deployment. Spring Boot 4 is verified; Spring Boot 3 compatibility is not asserted. Java 21 remains the baseline; no preview structured-concurrency API is used.

## PR #2 review follow-up

Per-attempt work now stays on its configured executor. Node, attempt and retry schedulers only trigger work; the JVM-wide DAG timer dispatches cancellation asynchronously. Cancellation and listener delivery execute elsewhere, while slow terminal listeners can still delay their own request. Trace failures cannot prevent terminal publication, and cancellation waits for an already-claimed result to settle. Shared-platform nesting uses the recommended deadline-and-warning policy. The examples constrain Jackson through BOM 2.21.10. `ExecutionIsolationSpec` controls cross-request listener blocking, tracing failures, result publication and batch dispatch to exercise these paths without probabilistic race loops.

### Thread dispatch after the second review

| Work | Execution thread |
| --- | --- |
| Node, attempt and delayed retry timer | Scheduler submits the trigger to a shared cached daemon platform pool. |
| DAG deadline cancellation | JVM-wide timer submits cancellation to the same platform control pool. |
| Blocking command attempt | Configured node executor, including supervised attempts; a direct executor uses its submitting thread. |
| Successful supervised blocking attempt | Original node worker publishes the result directly. |
| Client-stage continuation or failed supervised attempt | Virtual thread, avoiding business callbacks on client event loops. |
| Fallback function after node timeout, batch failure or submission rejection | Virtual thread, independent of node-pool capacity. |
| Ordinary failure fallback without supervision | Current node worker. |
| Listener | Thread draining the node's event queue, with captured caller context and serialized notifications. |

The control pool has a JVM lifetime, uses daemon threads with inheritable thread locals disabled, and retires workers after 60 seconds idle. Blocking listeners during many simultaneous deadlines can temporarily increase its platform thread count. Virtual-thread fallback and failure processing can still wait for busy carriers; keep CPU work on bounded platform pools and avoid blocking inside `synchronized` on Java 21. The saturation regression cases cover node deadlines, DAG deadlines, delayed retries, successful supervised attempts and prompt interruption by the attempt watchdog while all virtual-thread carriers are busy.
