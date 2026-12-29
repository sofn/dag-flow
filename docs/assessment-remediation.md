# Assessment remediation

The 2026-12-28 assessment of master `3913376` is the baseline. This change preserves the public builder entry points and addresses the findings through the existing execution engine.

| Finding | Resolution |
| --- | --- |
| P0-1: Error, batch parameter failure and rejected dependent submissions hang | Catch Throwable at dispatch/start boundaries and complete the node future; execute batch preparation on the node executor. Error is never retried or passed to fallback. Regression tests cover all three failure paths. |
| P0-2: executor accumulation | Create isolated pools on first use, remove prestarting, close replaced configurations, reclaim idle scheduler threads, cancel pending timer tasks and close builders in documentation and benchmarks. A regression runs 200 closed builders and checks owned thread counts. |
| P0-3: constructor cache race | Use ClassValue for thread-safe constructor lookup without preventing class unloading. Concurrent first registration is covered. |
| P0-4: timeout and cancellation | Track interruptible FutureTask handles and explicit node states; start the DAG deadline before submissions; cancel waiting nodes, running work and scheduled retries; run timeout fallback on the node executor. ANY/AT_LEAST_N interrupt unfinished batch items. Expose cancellation through the execution context and runner. Default executors use a queue capacity of at least 1024 and reject overload instead of blocking the submitting thread. |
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
