plugins {
    application
}

dependencies {
    implementation(platform("com.fasterxml.jackson:jackson-bom:2.21.10"))
    implementation(project(":dag-flow-core"))
    implementation(project(":dag-flow-resilience4j"))
    implementation(project(":dag-flow-sentinel"))
    implementation(project(":dag-flow-spring-cloud-circuitbreaker"))
    implementation("org.springframework.ai:spring-ai-openai:2.0.4")

    implementation("org.springframework:spring-context:7.0.12")
    implementation("org.springframework.cloud:spring-cloud-commons:5.0.6")

    testImplementation(project(":dag-flow-spring-boot-starter"))
    testImplementation("org.springframework.boot:spring-boot-starter-test:4.1.4") {
        exclude(module = "spring-boot-starter-logging")
    }
    testImplementation("org.springframework.boot:spring-boot-starter-web:4.1.4") {
        exclude(module = "spring-boot-starter-logging")
    }
}

application {
    mainClass.set("com.lesofn.dagflow.examples.DagFlowExamplesApplication")
}

tasks.register<JavaExec>("runEcommerce") {
    group = "application"
    description = "Run the e-commerce pricing example"
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("com.lesofn.dagflow.examples.EcommercePricingExample")
}

tasks.register<JavaExec>("runApi") {
    group = "application"
    description = "Run the API orchestration with timeout/fallback example"
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("com.lesofn.dagflow.examples.ApiOrchestrationExample")
}

tasks.register<JavaExec>("runBatch") {
    group = "application"
    description = "Run the batch processing example"
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("com.lesofn.dagflow.examples.BatchProcessingExample")
}

tasks.register<JavaExec>("runResilience") {
    group = "application"
    description = "Run the Resilience4j/Sentinel resilience example"
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("com.lesofn.dagflow.examples.ResilienceExample")
}

tasks.register<JavaExec>("runVirtualThreads") {
    group = "application"
    description = "Run the virtual thread vs platform thread benchmark"
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("com.lesofn.dagflow.examples.VirtualThreadBenchmarkExample")
}

tasks.register<JavaExec>("runSpring") {
    group = "application"
    description = "Run the Spring bean dependency example"
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("com.lesofn.dagflow.examples.SpringBeanExample")
}

tasks.register<JavaExec>("runSerialization") {
    group = "application"
    description = "Run the serialization example"
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("com.lesofn.dagflow.examples.SerializationExample")
}

tasks.register<JavaExec>("runErrorHandling") {
    group = "application"
    description = "Run the DAG-level error handling example"
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("com.lesofn.dagflow.examples.ErrorHandlingExample")
}

tasks.register<JavaExec>("runResultCondition") {
    group = "application"
    description = "Run the result-aware conditional execution example"
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("com.lesofn.dagflow.examples.ResultConditionExample")
}

tasks.register<JavaExec>("runConcurrentBuilder") {
    group = "application"
    description = "Run the thread-safe builder concurrency example"
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("com.lesofn.dagflow.examples.ConcurrentBuilderExample")
}

tasks.register<JavaExec>("runRoadmapP0") {
    group = "application"
    description = "Run the P0 roadmap capabilities example"
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("com.lesofn.dagflow.examples.RoadmapP0Example")
}

tasks.register<JavaExec>("runSpringAi") {
    group = "application"
    description = "Call configured Spring AI primary and backup models"
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("com.lesofn.dagflow.examples.SpringAiOrchestrationExample")
}
