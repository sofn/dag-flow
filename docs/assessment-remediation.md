# Assessment remediation

The 2026-12-28 assessment of master `3913376` is the baseline. This change preserves the public builder entry points and addresses the findings through the existing execution engine.

| Finding | Resolution |
| --- | --- |
| P0-1: Error, batch parameter failure and rejected dependent submissions hang | Catch Throwable at dispatch/start boundaries and complete the node future; execute batch preparation on the node executor. Error is never retried or passed to fallback. Regression tests cover all three failure paths. |
| P0-2: executor accumulation | Create isolated pools on first use, remove prestarting, close replaced configurations, reclaim idle scheduler threads, cancel pending timer tasks and close builders in documentation and benchmarks. A regression runs 200 closed builders and checks owned thread counts. |
| P0-3: constructor cache race | Use ClassValue for thread-safe constructor lookup without preventing class unloading. Concurrent first registration is covered. |
| P0-4: timeout and cancellation | Track interruptible FutureTask handles and explicit node states; start the DAG deadline before submissions; cancel waiting nodes, running work and scheduled retries; run timeout fallback on a virtual thread so a saturated pool cannot delay it. ANY/AT_LEAST_N interrupt unfinished batch items. Expose cancellation through the execution context and runner; cancelling a task never interrupts the calling thread when it runs there. Default executors use unbounded queues with the I/O core pool at full size, so overload is absorbed instead of rejecting large batches. Closing a builder cancels active runners waiting for retries. |
| P1-1: serialized retries and lost trace context | Scheduler only dispatches to the original executor, with captured OpenTelemetry context. Concurrent blocking retries are covered. |
| P1-2 / P1-3: Sentinel exceptions | Report business failures with Tracer.traceEntry; remove jOOL exception wrappers so fallback receives the original BlockException. A regression verifies exception-count circuit breaking and the fallback exception type. |
| P1-4: resilience nodes ignore virtual threads | All three resilience commands implement AsyncCommand. This intentionally changes their default pool from sync to async. |
| P1-5 / P1-8: class lookup | Keep snapshot registration order and register instance types; Spring bean nodes register the AOP target class. Distinct instance values verify first-registration lookup. |
| P1-6 / P1-7: duplicate names and overwritten conditions | Reject duplicate lambda names at build time and combine conditions with AND. |
| P1-9: DynamicDag differences | Extend JobBuilder, reuse execution and configuration, parse command-declared dependencies, preserve covariant configuration methods, validate existing named dependencies and self-cycles without rebuilding the graph per addition. The runner still checks the complete graph. |
| P1-10: empty replay page | Document explicit store insertion in finally around a replay-enabled execution. Endpoint enablement does not automatically record application-created builders. This is the assessment's documented manual-insertion option. |
| P1-11: inaccurate replay | Record explicit terminal states, start batch timing once and publish final records before returning. Timeout fallback remains TIMEOUT; skipped nodes are SKIPPED. The HTML detail displays the state. |
| P1-12 / P1-13: failed replay and timeout tracing | Expose replay through context after failure, finish observability before returning, and end timeout spans with ERROR. |
| P1-14: unpublished coordinates | Configure Maven publications, local publication and optional private repository URL/credentials. Do not claim a Maven Central release. A real private upload requires deployment configuration. |
| P1-15: exported core API | Apply java-library and export core with api; export the OpenTelemetry API exposed in public signatures. |
| P2-1: constructor cache prevents unloading | ClassValue replaces the global strong Class-keyed map. |
| P2-2: multiple Spring contexts | Add explicit builder springContext binding and prevent destruction of an older holder from clearing a newer context. The documented legacy static lookup continues to select the most recently injected context. |
| P2-3: context-path links | Build replay links from the current servlet context, with a regression for /application. |
| P2-4: null TimeLimiter scheduler | Reject a non-null limiter with a null scheduler instead of silently ignoring the limiter. |
| P2-5: DynamicDag global executor | DynamicDag now owns the same isolated, lazy executor configuration as JobBuilder. |
| P2-6: truncated timeline heading | Remove the ruler code that truncated the whole output buffer. |

Additional recommendations are addressed by removing Guava, jOOL and both Commons runtime libraries; upgrading OpenTelemetry, Spring Boot 4.1.4, Spring Framework 7.0.12, Spring Cloud and verification-tool dependencies; repairing the actual benchmark task; updating both READMEs and AGENTS.md; adding Java 21/25 CI, Checkstyle, dependency locks and wrapper integrity checks; and providing a fake-client AI retrieval/merge/timeout-fallback example. Retry configuration now validates arguments and supports a failure predicate and exponential backoff. Unused historical public APIs remain deprecated for compatibility rather than being deleted.

The default failure policy continues to wait for other nodes; applications can select failFast(true). Java 21 and Spring Boot 4 remain the supported baseline; Spring Boot 3 compatibility is not claimed. Client interruption is cooperative, so non-interruptible clients need their own request deadlines. Selecting an operational private repository, production workload and additional maintainers remains an owner deployment decision.

## Validation

| Check | Result |
| --- | --- |
| Java 21 clean build, tests, benchmark, examples and publishToMavenLocal | Passed; 319 ordinary tests and 6 benchmark scenarios |
| Java 21 final build and refreshed local publications | Passed; 319 tests, 0 failures |
| Java 25 clean build, tests, benchmark and examples, with dependency verification enabled | Passed; 319 ordinary tests and 6 benchmark scenarios |
| Final Checkstyle dependencies on Java 21 and 25 | Passed |
| Cancellation-state follow-up and tracing regressions | Passed |
| Direct execution of the published examples JAR | Passed, including interrupted primary model and backup response |
| Independent Maven-local extension consumer | Compiled and ran with only the resilience4j extension dependency; core API was exposed transitively |
| All four extension POMs | core dependency has compile scope |
| OSV batch scan of final dependency locks, including tests and Checkstyle | 214 unique Maven coordinates; no matching advisories on 2026-12-30 |
| Complete dependency resolution from a fresh Gradle cache | Passed clean build, 319 tests, 6 benchmarks and examples; captured parent POMs missing from the original warm cache |
| Official Gradle 9.5.1 wrapper checksum | Matched 497c8c2a7e5031f6aa847f88104aa80a93532ec32ee17bdb8d1d2f67a194a9c7 |
| git diff --check | Passed |

CI repeats the final tree's build, tests, benchmark and examples on Java 21 and 25 and uploads reports. The private publication mechanism is validated locally; an operational repository URL and credentials are deliberately supplied by deployment configuration.

## Review follow-up

The PR review of `fb64798` found that the new cancellation machinery and pool policy introduced regressions that the virtual-thread-only tests did not cover. This tree fixes them:

| Review item | Fix |
| --- | --- |
| 1: caller thread interrupted | Node tasks record their runner thread and cancel without interruption when stopping from that same thread. |
| 2: close() hangs pending retries | The builder tracks active runners and cancels them after closing its pools. |
| 3: reduced concurrency and rejected large batches | I/O core pool is CPU × 8 with idle-thread reclaim, and queues are unbounded; the overload tradeoff is memory instead of explicit rejection. Supply a bounded pool via `DagFlowExecutor.custom(...)` when backpressure is required. |
| 4: delayed timeout fallback on a saturated pool | Fallback runs on a virtual thread instead of the saturated node pool. |
| 5: batch timeout loses TimeoutException and fallback | The batch aggregation callback returns immediately while the node is stopping. |
| 6: retries lose trace context | The captured OpenTelemetry context wraps the task submitted to the execution thread, not the scheduler task. |
| 7: DAG timeout blocked by a same-thread downstream node | `completeAttempt` only checks state under the lock and completes the future outside it. |
| 9: skipped nodes shown as failed | `SKIPPED` is a successful state in replay records. |
| 13: quadratic task registration | Node tasks, scheduled tasks and batch children use `ConcurrentLinkedQueue` instead of `CopyOnWriteArrayList`. |

`CancellationPlatformSpec` adds coverage on default platform pools, user-supplied pools, same-thread executors and saturated `CallerRunsPolicy` pools for interruption, cancellation, fail-fast, timeout fallback, retries, batch timeouts, builder shutdown and large batches. The two READMEs and this document now describe the unbounded-queue policy consistently.

## Second review follow-up

The review of `d2eef3b` re-tested cancellation and shutdown from cross-thread and concurrent-close angles. This tree fixes:

| Review item | Fix |
| --- | --- |
| 1: caller thread still interrupted by scheduler-driven timeout | `NodeTask` records whether an interrupt was sent and clears its own interrupt flag when the task finishes on a caller-owned thread. |
| 2: close during startup leaves a run waiting | `JobRunner` records early cancellation and publishes `runningNodes` only after every node future exists, then applies the pending cancellation. |
| 3: fallback started twice and both results lost | `DagNode` allows at most one fallback per node; a timeout while a failure fallback is already running lets that fallback finish. |
| 4: `close()` waits on its own lock, causing a fixed 5s stall | `DagFlowExecutor.close()` only marks and shuts down pools under the lock, and waits outside it with one shared deadline. |
| 5: `try-with-resources` `close()` waits 5s per pool for abandoned work | `JobBuilder.close()` passes a zero wait when no run is active, so abandoned non-interruptible work is stopped without delaying shutdown. |
| 6: Resilience4j `TimeLimiter` does not interrupt the call | `Resilience4jCommand` submits a real `Future` so Resilience4j's `cancel(true)` interrupts the running call; caller interruption cancels the `Future` too. |
| 7: timeout fallback bypasses the node pool | Documented tradeoff of running fallbacks on virtual threads; use `Bulkhead` or a semaphore inside the fallback to protect the backup service. |
| 8: bounded pool rejection skips fallback | Node submission and retry rejection call `fallback(context, cause)` when configured; rejected batch items complete their child future exceptionally. |
| 9: examples published | `dag-flow-examples` no longer declares a Maven publication. |
| 10: `DynamicDag` rollback residue | `DagNodeFactory.removeNode` also removes the class index entry. |
| 11: documentation inaccuracies | Both READMEs describe scheduler-based timeouts, bounded-pool rejection fallback, shared close deadlines, caller-interrupt cleanup and the fallback concurrency tradeoff. |

`CancellationFollowUpSpec` and the `Resilience4jDagSpec` timeout regression cover these fixes, including startup/close races and rejection fallback.

## Third review follow-up

The review of `6b8c299` found a regression with shared executors and edge cases in rejection fallback:

| Review item | Fix |
| --- | --- |
| 1: closing a builder sharing a `DagFlowExecutor` hangs or interrupts another builder | Builders only close executors they own (`ownsExecutor`); executors supplied via `executor(...)` remain caller-owned and must be closed by the caller. `close()` on such a builder still cancels its own active runners. |
| 2: running a closed builder silently returns fallbacks | Rejection from a closed `DagFlowExecutor` or an already-shut-down node pool fails with `RejectedExecutionException`; overload fallback logs a WARN. |
| 3: late rejection discards a running timeout fallback | Rejection arriving while `stopping` (timeout or cancellation already owns the outcome) is ignored. |
| 4: failed batches skip fallback | Batch child failures, rejected batch items and `batchParam` errors route through `failBatch`, invoking fallback once unless stopping, failed with `Error` or closed. |
| 5: TimeLimiter loses trace context | The submitted `Callable` is wrapped with `Context.current()` before submission to the TimeLimiter executor. |
| 6: README fallback/interrupt wording | Both READMEs clarify that only timeout and rejection fallbacks run on virtual threads, that running work on a caller thread may be interrupted before the interrupt flag is cleared, and the `executor(...)` ownership rule. |

`ExecutorOwnershipSpec` and the TimeLimiter span regression cover these fixes.

## Fourth review follow-up

The review of `4eaf180` identified two remaining lifecycle races:

| Review item | Fix |
| --- | --- |
| 1: closing a shared executor leaves retry waits or discarded queued tasks hanging | Each run registers a cancellation action with its captured executor and removes it on completion. Shutdown cancels unfinished runs after the shared pool deadline, including on interruption, without closing caller-supplied pools. Registration and shutdown use the same lock, so runs arriving after shutdown starts fail with `RejectedExecutionException`. Notifications run outside the lock; completed runs are removed and the action registry is cleared. Repeated or concurrent close calls leave the shutdown deadline to the first caller. |
| 2: batch failure racing with timeout discards a running fallback | A batch failure that loses the fallback-start compare-and-set returns immediately, preserving the result of the already-running fallback. Errors, closed executors and failures without fallback still complete exceptionally. |

`ExecutorCloseSpec` uses latches and executor queues to exercise retry waits, discarded work and shutdown boundaries. `BatchFallbackRaceSpec` controls the failure/timeout ordering to verify that the winning fallback result survives without probabilistic stress loops. Both READMEs document direct shared-executor shutdown.

## Additional timeout race follow-up

A further review of `7ca465c` found that an ordinary node failure could overwrite a timeout fallback when a slow `retryWhen` predicate returned false after the timeout had taken ownership. This race predates the review fixes.

After evaluating retry eligibility, `attemptExecute` rechecks completion and stopping before choosing failure fallback. The fallback branch then uses the existing fallback-start compare-and-set, so a timeout winning after that check causes the failure path to return instead of completing the node exceptionally.

`NodeFallbackRaceSpec` covers both async and calculation commands with a blocked retry predicate, a held timeout fallback and a worker sentinel. It verifies that the node stays pending until the timeout fallback returns, receives the original `TimeoutException` and runs neither an extra fallback nor a retry.

## Final review follow-up

The final review of `eb7909f` found four nonblocking integration and cancellation issues:

| Review item | Fix |
| --- | --- |
| 1: published extension examples cannot compile with only the extension dependency | Resilience4j's public decorator libraries and Sentinel's rule library are `api` dependencies. The examples no longer declare those libraries separately, and all module locks are regenerated. Separate consumers compile against each extension published to an isolated local repository, using both Gradle metadata and POM-only resolution. |
| 2: fail-fast cancellation bypasses the checked exception and error-handler contract | The fail-fast aggregation callback wraps bare `CancellationException` in `CompletionException`, preserving `ExecutionException` and the original cancellation cause for `onError`. |
| 3: startup cancellation leaks a framework interrupt on a caller thread | `NodeTask.stop()` records cross-thread interruption intent before cancellation even when its wrapper runner has not been published. `run()` remembers whether the task was pending on entry, preserving existing caller interrupts when a pre-cancelled task is invoked later. |
| 4: the documented root dependency task does not update module locks | Both READMEs list each module's dependency task explicitly in the lock-regeneration command. |

`FailFastCancellationSpec` verifies default and fail-fast cancellation with RETHROW and IGNORE. `NodeTaskInterruptSpec` controls the runner-publication boundary and verifies pre-cancelled caller interrupt preservation. [Release notes](release-notes.md) record executor ownership, unbounded queues, resilience-node scheduling and initial rollout guidance.

The DAG timeout interruption regression waits for business-task startup and holds the task active with a latch before checking interruption, exception wrapping and downstream side effects.

The report identified periodic randomized DAG combinations and an atomic node outcome as follow-up work. The request-orchestration roadmap change implements both; see [roadmap implementation](roadmap-implementation.md).
