plugins {
    id("dagflow.common")
}

dependencies {
    implementation("org.apache.commons:commons-lang3:3.20.0")
    implementation("org.apache.commons:commons-collections4:4.5.0")
    implementation("com.google.guava:guava:33.6.0-jre")
    implementation("org.jooq:jool:0.9.14")
    implementation("org.slf4j:slf4j-api:2.0.18")

    compileOnly("org.springframework:spring-context:7.0.8")
    testImplementation("org.springframework:spring-context:7.0.8")
    testImplementation("org.springframework:spring-test:7.0.8")
}
