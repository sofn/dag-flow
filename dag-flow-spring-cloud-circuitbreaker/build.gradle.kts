dependencies {
    implementation(project(":dag-flow-core"))
    compileOnly("org.springframework.cloud:spring-cloud-commons:4.3.3") {
        isTransitive = false
    }

    testImplementation("org.springframework.cloud:spring-cloud-starter-circuitbreaker-resilience4j:3.3.3") {
        exclude(module = "spring-boot-starter-logging")
    }
    testImplementation("io.github.resilience4j:resilience4j-bulkhead:2.2.0")
}
