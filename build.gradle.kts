import org.gradle.testing.jacoco.tasks.JacocoReport

plugins {
    base
}

allprojects {
    group = "com.lesofn"
    version = providers.gradleProperty("dagflowVersion").getOrElse("1.0-SNAPSHOT")
}

subprojects {
    apply(plugin = "java-library")
    // Examples are runnable demonstrations, not a published library artifact.
    if (project.name != "dag-flow-examples") {
        apply(plugin = "maven-publish")
    }
    apply(plugin = "groovy")
    apply(plugin = "jacoco")
    apply(plugin = "checkstyle")
    configure<CheckstyleExtension> {
        toolVersion = "10.26.1"
        configFile = rootProject.file("config/checkstyle/checkstyle.xml")
    }

    configure<JavaPluginExtension> {
        if (project.name != "dag-flow-examples") withSourcesJar()
        toolchain {
            languageVersion.set(JavaLanguageVersion.of(providers.gradleProperty("dagflowJavaVersion").getOrElse("21").toInt()))
        }
    }

    repositories {
        mavenCentral()
    }

    tasks.withType<JavaCompile> {
        options.encoding = "UTF-8"
    }

    tasks.withType<Test> {
        useJUnitPlatform {
            if (name != "benchmark" && name != "stressTest") excludeTags("benchmark", "stress")
        }
        if (name == "test") finalizedBy(tasks.named("jacocoTestReport"))
    }

    tasks.withType<JacocoReport> {
        dependsOn(tasks.named("test"))
        reports {
            xml.required.set(true)
            html.required.set(true)
        }
    }

    tasks.register<Test>("benchmark") {
        description = "Run performance benchmark tests"
        group = "verification"
        testClassesDirs = project.the<SourceSetContainer>()["test"].output.classesDirs
        classpath = project.the<SourceSetContainer>()["test"].runtimeClasspath
        useJUnitPlatform {
            includeTags("benchmark")
        }
        testLogging {
            showStandardStreams = true
        }
    }

    tasks.register<Test>("stressTest") {
        description = "Run seeded randomized DAG combinations"
        group = "verification"
        testClassesDirs = project.the<SourceSetContainer>()["test"].output.classesDirs
        classpath = project.the<SourceSetContainer>()["test"].runtimeClasspath
        useJUnitPlatform { includeTags("stress") }
        systemProperty("dagflow.stress.iterations", providers.gradleProperty("dagflowStressIterations").getOrElse("2000"))
        systemProperty("dagflow.stress.seed", providers.gradleProperty("dagflowStressSeed").getOrElse("20261231"))
    }

    dependencies {
        add("compileOnly", "org.projectlombok:lombok:1.18.46")
        add("annotationProcessor", "org.projectlombok:lombok:1.18.46")

        add("api", platform("io.opentelemetry:opentelemetry-bom:1.67.0"))
        add("api", "io.opentelemetry:opentelemetry-api")
        add("api", "io.opentelemetry:opentelemetry-context")

        add("testImplementation", platform("org.springframework.boot:spring-boot-dependencies:4.1.4"))
        add("testImplementation", enforcedPlatform("org.apache.groovy:groovy-bom:4.0.34"))

        add("testCompileOnly", "org.projectlombok:lombok:1.18.46")
        add("testAnnotationProcessor", "org.projectlombok:lombok:1.18.46")
        add("testImplementation", "org.apache.logging.log4j:log4j-core:2.25.6")
        add("testImplementation", "org.apache.logging.log4j:log4j-slf4j2-impl:2.25.6")
        add("testImplementation", "io.opentelemetry:opentelemetry-sdk-testing")
        add("testRuntimeOnly", "io.opentelemetry:opentelemetry-api-incubator:1.67.0-alpha")
        add("testImplementation", "org.apache.groovy:groovy-all:4.0.34")
        add("testImplementation", platform("org.spockframework:spock-bom:2.3-groovy-4.0"))
        add("testImplementation", "org.spockframework:spock-core")
    }
}

subprojects {
    if (project.name != "dag-flow-examples") {
        configure<PublishingExtension> {
            publications {
                create<MavenPublication>("mavenJava") {
                    from(components["java"])
                    pom {
                        name.set(project.name)
                        description.set("Request-scoped DAG orchestration with parallel execution, resilience and observability")
                        url.set("https://github.com/sofn/dag-flow")
                        licenses {
                            license {
                                name.set("Apache License, Version 2.0")
                                url.set("https://www.apache.org/licenses/LICENSE-2.0.txt")
                            }
                        }
                        scm {
                            url.set("https://github.com/sofn/dag-flow")
                            connection.set("scm:git:https://github.com/sofn/dag-flow.git")
                        }
                        developers {
                            developer { id.set("sofn"); name.set("sofn") }
                        }
                    }
                }
            }
            providers.gradleProperty("dagflowRepositoryUrl").orNull?.let { repositoryUrl ->
                repositories {
                    maven {
                        url = uri(repositoryUrl)
                        credentials {
                            username = providers.environmentVariable("DAGFLOW_REPOSITORY_USERNAME").orNull
                            password = providers.environmentVariable("DAGFLOW_REPOSITORY_PASSWORD").orNull
                        }
                    }
                }
            }
        }
    }
    dependencyLocking { lockAllConfigurations() }
}

subprojects {
    configurations.named("checkstyle") {
        resolutionStrategy.eachDependency {
            val patchedVersion = when ("${requested.group}:${requested.name}") {
                "com.google.guava:guava" -> "33.7.2-jre"
                "org.apache.commons:commons-lang3" -> "3.20.0"
                "org.bouncycastle:bcprov-jdk18on" -> "1.85"
                "org.codehaus.plexus:plexus-utils" -> "3.6.1"
                "org.apache.httpcomponents.client5:httpclient5" -> "5.6.5"
                "org.apache.httpcomponents.core5:httpcore5" -> "5.4.4"
                "org.apache.httpcomponents.core5:httpcore5-h2" -> "5.4.4"
                else -> null
            }
            if (patchedVersion != null) {
                useVersion(patchedVersion)
                because("Use patched verification-tool dependencies")
            }
        }
    }
}

subprojects {
    dependencies {
        constraints {
            add("testImplementation", "org.bouncycastle:bcprov-jdk18on:1.85")
            add("testImplementation", "org.bouncycastle:bctls-jdk18on:1.85")
            add("testImplementation", "org.bouncycastle:bcutil-jdk18on:1.85")
        }
    }
}
