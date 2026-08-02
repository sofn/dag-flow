plugins {
    java
    groovy
    idea
    jacoco
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(21))
    }
}

repositories {
    maven("https://maven.aliyun.com/repository/public/")
    mavenLocal()
    mavenCentral()
}

tasks.withType<JavaCompile> {
    options.encoding = "UTF-8"
}

tasks.withType<Test> {
    useJUnitPlatform {
        excludeTags("benchmark")
    }
    finalizedBy(tasks.jacocoTestReport)
}

tasks.jacocoTestReport {
    dependsOn(tasks.test)
    reports {
        xml.required.set(true)
        html.required.set(true)
    }
}

tasks.register<Test>("benchmark") {
    description = "Run performance benchmark tests"
    group = "verification"
    useJUnitPlatform {
        includeTags("benchmark")
    }
    testLogging {
        showStandardStreams = true
    }
}

dependencies {
    compileOnly("org.projectlombok:lombok:1.18.46")
    annotationProcessor("org.projectlombok:lombok:1.18.46")

    implementation(platform("io.opentelemetry:opentelemetry-bom:1.40.0"))
    implementation("io.opentelemetry:opentelemetry-api")
    implementation("io.opentelemetry:opentelemetry-context")

    testCompileOnly("org.projectlombok:lombok:1.18.46")
    testAnnotationProcessor("org.projectlombok:lombok:1.18.46")
    testImplementation("org.apache.logging.log4j:log4j-core:2.25.4")
    testImplementation("org.apache.logging.log4j:log4j-slf4j2-impl:2.25.4")
    testImplementation("io.opentelemetry:opentelemetry-sdk-testing")
    testImplementation("org.apache.groovy:groovy-all:4.0.24")
    testImplementation(platform("org.spockframework:spock-bom:2.3-groovy-4.0"))
    testImplementation("org.spockframework:spock-core")
}
