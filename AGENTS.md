# dag-flow

DAG-based multi-threaded parallel computation framework in Java. Simplifies development of parallel tasks by automatically maximizing parallelism based on declared dependency relationships.

## Project Info

- **Language:** Java 21
- **Build:** Gradle 9.5.1 (wrapper), Kotlin DSL, multi-module project
- **Group:** `com.lesofn`
- **Package:** `com.lesofn.dagflow`
- **Shared configuration:** root `build.gradle.kts` via `subprojects { ... }`

## Modules

| Module | Description | Key Dependencies |
|---|---|---|
| `dag-flow-core` | Core DAG framework: API, builder, runner, executor | slf4j |
| `dag-flow-resilience4j` | Resilience4j extension (circuit breaker, retry, bulkhead, rate limiter, time limiter) | dag-flow-core, resilience4j-* |
| `dag-flow-sentinel` | Alibaba Sentinel extension (flow control, degrade, fallback) | dag-flow-core, sentinel-core 1.8.8 |
| `dag-flow-spring-cloud-circuitbreaker` | Spring Cloud Circuit Breaker abstraction extension | dag-flow-core, spring-cloud-commons |
| `dag-flow-spring-boot-starter` | Spring Boot 4 auto-configuration starter | dag-flow-core, spring-boot-autoconfigure 4.1.4 |
| `dag-flow-examples` | Runnable examples demonstrating core, resilience, batch, virtual threads, Spring integration | dag-flow-core, dag-flow-resilience4j, dag-flow-sentinel, dag-flow-spring-cloud-circuitbreaker, dag-flow-spring-boot-starter (test) |

## Build & Test Commands

```bash
./gradlew build                    # Build all modules
./gradlew test                     # Run all tests (Spock/JUnit 5)
./gradlew :dag-flow-core:test     # Run core tests only
./gradlew :dag-flow-resilience4j:test  # Run resilience4j tests only
./gradlew :dag-flow-sentinel:test  # Run Sentinel tests only
./gradlew :dag-flow-spring-cloud-circuitbreaker:test  # Run Spring Cloud Circuit Breaker tests only
./gradlew :dag-flow-spring-boot-starter:test  # Run spring boot starter tests only
./gradlew :dag-flow-examples:run   # Run all runnable examples
./gradlew :dag-flow-examples:test  # Run Spring Boot replay example test
./gradlew clean build              # Clean build
```

Jacoco coverage reports are generated under `build/reports/jacoco/test/` for each module.

## Architecture

### Core Module (`dag-flow-core`)

1. **API Layer** (`api/`) — Command interfaces: `DagFlowCommand` (root), `SyncCommand`, `AsyncCommand`, `CalcCommand`, `BatchCommand`, plus lambda wrappers (`FunctionCommand`, `ConsumerCommand`)
2. **Context** (`api/context/`) — `DagFlowContext` (abstract, user-subclassed), `DagFlowContextInjection` (context injection for extensions)
3. **Model** (`model/`) — `DagNode` (runtime node with future), `DagNodeFactory` (creation/registry), `DagNodeCheck` (DFS cycle detection)
4. **Builder/Runner** — `JobBuilder` (fluent DAG construction, extensible, thread-safe via per-execution `DagNode` snapshots), `JobRunner` (CompletableFuture-based execution engine)
5. **Executor** (`executor/`) — Default thread pools: `ASYNC_DEFAULT_EXECUTOR` (I/O, 2x-8x CPU), `CALC_DEFAULT_EXECUTOR` (CPU, cores+1), `newVirtualThreadExecutor()` (Java 21 virtual threads)
6. **Error Handling** (`error/`) — `DagFlowErrorHandler` + `ErrorDecision` for DAG-level error handling (`RETHROW` / `IGNORE`)
7. **Conditional Execution** — `dependIf(Class, BiPredicate)` overloads that receive the dependency's typed result
8. **Serialization** — `DagFlowContext`, `DagFlowReplay`, `NodeReplayRecord` implement `Serializable`
9. **Spring** (`spring/`) — Optional Spring integration via `SpringContextHolder`

### Resilience4j Module (`dag-flow-resilience4j`)

- `Resilience4jCommand` — Wraps functions with Resilience4j decorators (CircuitBreaker, Retry, Bulkhead, RateLimiter, TimeLimiter)
- `Resilience4jJobBuilder` — Extends `JobBuilder` with `addResilience4jNode()` method

### Sentinel Module (`dag-flow-sentinel`)

- `SentinelCommand` — Wraps functions with Sentinel `SphU.entry()`; fallback for `BlockException` and business exceptions
- `SentinelJobBuilder` — Extends `JobBuilder` with `addSentinelNode()` method

### Spring Cloud Circuit Breaker Module (`dag-flow-spring-cloud-circuitbreaker`)

- `SpringCloudCircuitBreakerCommand` — Wraps functions with Spring Cloud `CircuitBreaker`
- `SpringCloudCircuitBreakerJobBuilder` — Extends `JobBuilder` with `addCircuitBreakerNode()` method

### Spring Boot Starter Module (`dag-flow-spring-boot-starter`)

- `DagFlowAutoConfiguration` — Auto-registers `SpringContextHolder` bean, enabling `dependSpringBean()` out of the box
- `DagFlowProperties` — Configuration properties (`dagflow.enabled`, `dagflow.tracing-enabled`)
- Uses Spring Boot 4.1.4 (Spring Framework 7.0.12) auto-configuration mechanism

### Examples Module (`dag-flow-examples`)

Runnable end-to-end examples:
- `EcommercePricingExample` — parallel product/stock/coupon fetch + price calculation
- `ApiOrchestrationExample` — fallback on business exception and node-level timeout
- `BatchProcessingExample` — `BatchCommand` with `ALL` / `ANY` strategies
- `ResilienceExample` — Resilience4j, Sentinel, and Spring Cloud Circuit Breaker
- `VirtualThreadBenchmarkExample` — platform vs virtual thread I/O benchmark
- `SpringBeanExample` — `dependSpringBean()` with a Spring `ApplicationContext`
- `SpringBootReplayExampleTest` — Spring Boot auto-configuration + replay endpoint

## Key Dependencies

- **Core:** `slf4j-api`
- **Core (optional):** `spring-context` (compileOnly)
- **Resilience4j:** `resilience4j-circuitbreaker`, `resilience4j-timelimiter`, `resilience4j-ratelimiter`, `resilience4j-bulkhead`, `resilience4j-retry`
- **Sentinel:** `sentinel-core` 1.8.8
- **Spring Cloud Circuit Breaker:** `spring-cloud-commons` 5.0.6 (compile-only), test with `spring-cloud-starter-circuitbreaker-resilience4j` 5.0.3
- **Spring Boot Starter:** `spring-boot-autoconfigure` 4.1.4
- **All:** `lombok` 1.18.46 (compileOnly), Spock 2.3 + Groovy 4 + Log4j2 2.25.6 (test)

## Verification

CI checks Java 21 and 25, Checkstyle, tests, benchmarks and examples. Use `-PdagflowJavaVersion=25` to verify Java 25 locally. See README for resource ownership, cancellation and private publishing configuration.

Find current tests with `rg --files -g '*Spec.groovy' -g '*Test.java'`. Test counts and coverage are generated in each module's `build/reports/`; consult current reports rather than fixed counts. Dependencies are locked; update lockfiles and verification metadata when upgrading dependencies.
