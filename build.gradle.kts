import org.gradle.testing.jacoco.tasks.JacocoReport

plugins {
    base
}

allprojects {
    group = "com.lesofn"
    version = "1.0-SNAPSHOT"
}

subprojects {
    apply(plugin = "java")
    apply(plugin = "groovy")
    apply(plugin = "jacoco")

    configure<JavaPluginExtension> {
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
        finalizedBy(tasks.named("jacocoTestReport"))
    }

    tasks.withType<JacocoReport> {
        dependsOn(tasks.withType<Test>())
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
        add("compileOnly", "org.projectlombok:lombok:1.18.46")
        add("annotationProcessor", "org.projectlombok:lombok:1.18.46")

        add("implementation", platform("io.opentelemetry:opentelemetry-bom:1.40.0"))
        add("implementation", "io.opentelemetry:opentelemetry-api")
        add("implementation", "io.opentelemetry:opentelemetry-context")

        add("testCompileOnly", "org.projectlombok:lombok:1.18.46")
        add("testAnnotationProcessor", "org.projectlombok:lombok:1.18.46")
        add("testImplementation", "org.apache.logging.log4j:log4j-core:2.25.4")
        add("testImplementation", "org.apache.logging.log4j:log4j-slf4j2-impl:2.25.4")
        add("testImplementation", "io.opentelemetry:opentelemetry-sdk-testing")
        add("testImplementation", "org.apache.groovy:groovy-all:4.0.24")
        add("testImplementation", platform("org.spockframework:spock-bom:2.3-groovy-4.0"))
        add("testImplementation", "org.spockframework:spock-core")
    }
}
