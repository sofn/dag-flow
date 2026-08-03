dependencies {
    implementation(project(":dag-flow-core"))
    implementation("org.springframework.boot:spring-boot-autoconfigure:4.1.0")

    compileOnly("org.springframework:spring-web:7.0.8")
    compileOnly("org.springframework:spring-webmvc:7.0.8")

    annotationProcessor("org.springframework.boot:spring-boot-configuration-processor:4.1.0")

    testImplementation("org.springframework.boot:spring-boot-starter-test:4.1.0") {
        exclude(module = "spring-boot-starter-logging")
    }
    testImplementation("org.springframework.boot:spring-boot-starter:4.1.0") {
        exclude(module = "spring-boot-starter-logging")
    }
    testImplementation("org.springframework.boot:spring-boot-starter-web:4.1.0") {
        exclude(module = "spring-boot-starter-logging")
    }
    testImplementation("org.spockframework:spock-spring")
}
