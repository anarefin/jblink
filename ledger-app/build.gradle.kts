plugins {
    id("ledger.java-conventions")
    id("org.springframework.boot")
}

dependencies {
    implementation(project(":ledger-web"))
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.boot:spring-boot-starter-opentelemetry")
    implementation("io.micrometer:micrometer-tracing-bridge-otel")
    runtimeOnly("io.micrometer:micrometer-registry-prometheus")
    // JDBC spans (09 §2).
    runtimeOnly(libs.datasource.micrometer)
    testImplementation(project(":ledger-test-support"))
    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    testImplementation(libs.rest.assured)
    testImplementation("io.opentelemetry:opentelemetry-sdk-trace")
    testImplementation(libs.wiremock.standalone)
    // Jledger 13 CDC ITs: the deduping test consumer reads jblink.events.
    testImplementation("org.apache.kafka:kafka-clients")
}

tasks.named<org.springframework.boot.gradle.tasks.bundling.BootJar>("bootJar") {
    archiveFileName = "ledger.jar"
}
