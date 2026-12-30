dependencies {
    api(project(":dag-flow-core"))
    compileOnly("org.springframework.cloud:spring-cloud-commons:5.0.6") {
        isTransitive = false
    }

    testImplementation("org.springframework.cloud:spring-cloud-starter-circuitbreaker-resilience4j:5.0.3") {
        exclude(module = "spring-boot-starter-logging")
    }
    testImplementation("io.github.resilience4j:resilience4j-bulkhead:2.2.0")
}
