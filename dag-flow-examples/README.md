# dag-flow-examples

This module contains runnable examples that demonstrate the main features of `dag-flow`.

## Examples

| Example | Class | Description | Run Command |
|---|---|---|---|
| E-commerce Pricing | `EcommercePricingExample` | Parallel product/stock/coupon queries, CPU-bound price calculation, synchronous receipt | `./gradlew :dag-flow-examples:runEcommerce` |
| API Orchestration | `ApiOrchestrationExample` | Fallback on business exception and node-level timeout | `./gradlew :dag-flow-examples:runApi` |
| Batch Processing | `BatchProcessingExample` | `BatchCommand` with `ALL` and `ANY` strategies | `./gradlew :dag-flow-examples:runBatch` |
| Resilience | `ResilienceExample` | Resilience4j, Sentinel, and Spring Cloud Circuit Breaker wrappers | `./gradlew :dag-flow-examples:runResilience` |
| Virtual Thread Benchmark | `VirtualThreadBenchmarkExample` | 50 parallel I/O-bound tasks on platform vs virtual threads | `./gradlew :dag-flow-examples:runVirtualThreads` |
| Spring Bean Dependency | `SpringBeanExample` | Use `dependSpringBean` with a Spring `ApplicationContext` | `./gradlew :dag-flow-examples:runSpring` |
| Serialization | `SerializationExample` | Serialize/deserialize `DagFlowReplay` after a DAG run | `./gradlew :dag-flow-examples:runSerialization` |
| Error Handling | `ErrorHandlingExample` | DAG-level `onError` with `RETHROW`/`IGNORE` decisions | `./gradlew :dag-flow-examples:runErrorHandling` |
| Result-aware Condition | `ResultConditionExample` | `dependIf(Class, BiPredicate)` using the dependency result | `./gradlew :dag-flow-examples:runResultCondition` |
| Concurrent Builder | `ConcurrentBuilderExample` | Share one `JobBuilder` across multiple threads | `./gradlew :dag-flow-examples:runConcurrentBuilder` |
| Spring Boot Starter + Replay | `SpringBootReplayExampleTest` | Auto-configuration and `/dagflow/replay` data via `WebApplicationContextRunner` | `./gradlew :dag-flow-examples:test` |

## Run All Examples

```bash
./gradlew :dag-flow-examples:run
```

## Run Tests

```bash
./gradlew :dag-flow-examples:test
```
