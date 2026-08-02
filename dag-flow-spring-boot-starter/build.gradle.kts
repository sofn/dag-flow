plugins {
    id("dagflow.common")
}

dependencies {
    implementation(project(":dag-flow-core"))
    implementation("org.springframework.boot:spring-boot-autoconfigure:4.0.7")

    annotationProcessor("org.springframework.boot:spring-boot-configuration-processor:4.0.7")

    testImplementation("org.springframework.boot:spring-boot-starter-test:4.0.7") {
        exclude(module = "spring-boot-starter-logging")
    }
    testImplementation("org.springframework.boot:spring-boot-starter:4.0.7") {
        exclude(module = "spring-boot-starter-logging")
    }
    testImplementation("org.spockframework:spock-spring")
}
