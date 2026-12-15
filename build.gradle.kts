// Jblink ledger: one Spring Boot project (ADR 0009). The packages keep the layering
// common -> persistence -> service -> queue / security -> integration -> web -> app, and the
// ArchUnit rules in src/test/java/com/jblink/ledger/architecture enforce it.
//
//   ./gradlew check            # compile (Error Prone + NullAway), Spotless, tests, JaCoCo, ArchUnit
//   ./gradlew invariantTest    # Jledger 08 property, chaos and CDC suites (Docker)
//   ./gradlew slowTest         # 10 §5 scale checks
//   ./gradlew bootJar          # build/libs/ledger.jar
//
// Newman API tests (not part of `check`: the suite needs a running stack):
//   ./gradlew apiTestStack apiTest                 # start docker compose, then run every folder
//   ./gradlew apiTest -PapiFolder=07,16            # selected folders (+ the folders they depend on)
//   ./gradlew apiTest -PapiBaseUrl=https://host:8443 -PapiEnv=path/to/env.json -PapiMaxMs=5000
//   ./gradlew apiTest -PapiClientCert=c.pem -PapiClientKey=c-key.pem -PapiCaCert=ca.pem
//
// The ledger accepts only mTLS callers: Newman presents dev-certs/console.pem by default
// (scripts/dev-certs.sh makes it). Reports: build/reports/newman/.

import net.ltgt.gradle.errorprone.CheckSeverity
import net.ltgt.gradle.errorprone.errorprone

plugins {
    java
    jacoco
    alias(libs.plugins.spring.boot)
    alias(libs.plugins.spotless)
    alias(libs.plugins.errorprone)
}

group = "com.jblink.ledger"
version = "0.1.0-SNAPSHOT"

java {
    toolchain { languageVersion = JavaLanguageVersion.of(25) }
}

repositories { mavenCentral() }

dependencies {
    // Enforced so that transitive upgrades (for example ShedLock's spring-data-redis 4.2) never
    // override Boot's managed versions (ruling 11).
    val bootBom = enforcedPlatform("org.springframework.boot:spring-boot-dependencies:${libs.versions.spring.boot.get()}")
    implementation(bootBom)
    annotationProcessor(bootBom)
    testImplementation(bootBom)

    // common
    implementation("org.jspecify:jspecify")
    implementation("tools.jackson.core:jackson-databind")
    implementation("com.fasterxml.jackson.core:jackson-annotations")
    implementation("org.slf4j:slf4j-api")

    // persistence
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    implementation("org.springframework.boot:spring-boot-starter-flyway")
    runtimeOnly("org.flywaydb:flyway-database-postgresql")
    runtimeOnly("org.postgresql:postgresql")

    // service
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("io.micrometer:micrometer-core")

    // queue
    implementation(libs.redisson.starter)
    implementation(libs.shedlock.spring)
    implementation(libs.shedlock.redis)

    // security
    implementation("org.springframework.boot:spring-boot-starter-security")
    implementation(libs.bucket4j.core)
    implementation(libs.bucket4j.redisson)

    // integration
    implementation("org.springframework.boot:spring-boot-starter-restclient")
    implementation(platform(libs.awssdk.bom))
    implementation(libs.awssdk.s3)

    // web
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation(libs.springdoc.webmvc)
    implementation(libs.mapstruct)
    annotationProcessor(libs.mapstruct.processor)

    // app: operability
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.boot:spring-boot-starter-opentelemetry")
    implementation("io.micrometer:micrometer-tracing-bridge-otel")
    runtimeOnly("io.micrometer:micrometer-registry-prometheus")
    // JDBC spans (09 §2).
    runtimeOnly(libs.datasource.micrometer)

    // tests (src/test/java/com/jblink/ledger/testsupport holds the shared containers and checkers)
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    testImplementation("org.springframework.boot:spring-boot-starter-security-test")
    testImplementation("org.springframework.boot:spring-boot-testcontainers")
    testImplementation("org.testcontainers:testcontainers-postgresql")
    testImplementation("org.testcontainers:testcontainers-junit-jupiter")
    // Redis cut between commit and publish (ticket 13 resilience test, 10 §4).
    testImplementation("org.testcontainers:testcontainers-toxiproxy")
    testImplementation("org.postgresql:postgresql")
    testImplementation("org.flywaydb:flyway-core")
    testImplementation("org.flywaydb:flyway-database-postgresql")
    // A locally served JWK set and token minting for JWT tests (ticket 12, 10 §4).
    // Nimbus comes with the version Spring Security's JOSE support is built against.
    testImplementation("org.springframework.security:spring-security-oauth2-jose")
    testImplementation(libs.rest.assured)
    testImplementation(libs.wiremock.standalone)
    testImplementation("io.opentelemetry:opentelemetry-sdk-trace")
    // Jledger 13 CDC ITs: the deduping test consumer reads jblink.events.
    testImplementation("org.apache.kafka:kafka-clients")
    testImplementation(libs.jqwik)
    testImplementation(libs.archunit)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")

    errorprone(libs.errorprone.core)
    errorprone(libs.nullaway)
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.compilerArgs.addAll(listOf("-parameters", "-Xlint:all,-processing,-serial,-this-escape,-try", "-Werror"))
    options.errorprone {
        disableWarningsInGeneratedCode = true
        check("NullAway", CheckSeverity.ERROR)
        option("NullAway:OnlyNullMarked", "true")
        option("NullAway:JSpecifyMode", "true")
    }
}

// Error Prone (and NullAway) guard production code; tests stay lenient.
tasks.named<JavaCompile>("compileTestJava") {
    options.errorprone.enabled = false
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform {
        includeEngines("junit-jupiter", "jqwik", "archunit")
        // 10 §5 long-running tests are @Tag("slow"): only `slowTest` runs them, never `check`.
        // Jledger 08 property and chaos suites are @Tag("invariant") / @Tag("chaos"): only the
        // CI profile task `invariantTest` runs them. Jledger 13 CDC ITs (Kafka + Debezium) are
        // @Tag("cdc") and run there too.
        when (name) {
            "slowTest" -> includeTags("slow")
            "invariantTest" -> includeTags("invariant", "chaos", "cdc")
            else -> excludeTags("slow", "invariant", "chaos", "cdc")
        }
    }
    jvmArgs("-XX:+EnableDynamicAgentLoading", "-Xshare:off")
    maxHeapSize = "1g"
    testLogging { events("failed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
    finalizedBy(tasks.named("jacocoTestReport"))
}

// 10 §1: at least 85 % line coverage on the money/business packages (service.domain, service.impl).
tasks.named<JacocoCoverageVerification>("jacocoTestCoverageVerification") {
    dependsOn(tasks.named("test"))
    violationRules {
        rule {
            element = "PACKAGE"
            includes = listOf("com.jblink.ledger.service.domain*", "com.jblink.ledger.service.impl*")
            limit {
                counter = "LINE"
                minimum = "0.85".toBigDecimal()
            }
        }
    }
}

tasks.register<Test>("slowTest") {
    description = "Runs the @Tag(\"slow\") tests (10 §5 scale checks); not part of check."
    group = "verification"
    val test = sourceSets.named("test").get()
    testClassesDirs = test.output.classesDirs
    classpath = test.runtimeClasspath
}

tasks.register<Test>("invariantTest") {
    description = "Jledger 08 CI profile: invariant property tests and chaos tests (Docker); not part of check."
    group = "verification"
    val test = sourceSets.named("test").get()
    testClassesDirs = test.output.classesDirs
    classpath = test.runtimeClasspath
    failOnNoDiscoveredTests = false
    // Containers are shared per JVM; one fork keeps the suite inside its time budget.
    maxParallelForks = 1
}

tasks.named("check") { dependsOn(tasks.named("jacocoTestCoverageVerification")) }

// Jledger 19: the invariant check the load suite (load-tests/run-suite.sh) runs after each k6 run,
// against the compose database. Configured by env: UNLIMITED_BALANCES, JDBC_URL, ...
// (see LoadTestInvariantMain).
tasks.register<JavaExec>("loadTestInvariants") {
    description = "Jledger 19: checks the ledger invariants on a running stack."
    group = "verification"
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("com.jblink.ledger.testsupport.LoadTestInvariantMain")
}

tasks.named<org.springframework.boot.gradle.tasks.bundling.BootJar>("bootJar") {
    archiveFileName = "ledger.jar"
}

spotless {
    java {
        target("src/**/*.java")
        googleJavaFormat()
        removeUnusedImports()
    }
}

// --- Newman API tests (see api-tests/README.md) ---

val apiTestsDir = layout.projectDirectory.dir("api-tests")

val apiTestInstall by tasks.registering(Exec::class) {
    group = "verification"
    description = "Installs the pinned Newman toolchain (npm ci in api-tests/)."
    workingDir = apiTestsDir.asFile
    commandLine("npm", "ci", "--no-fund", "--no-audit")
    inputs.files(apiTestsDir.file("package.json"), apiTestsDir.file("package-lock.json"))
    outputs.dir(apiTestsDir.dir("node_modules"))
}

val apiTestCoverage by tasks.registering(Exec::class) {
    group = "verification"
    description = "Fails if a controller endpoint has no request in the Postman collection."
    workingDir = apiTestsDir.asFile
    commandLine("node", "coverage.mjs")
}

val apiTestStack by tasks.registering(Exec::class) {
    group = "verification"
    description = "Makes the dev mTLS certificates if needed, then starts docker compose."
    commandLine("sh", "-c", "scripts/dev-certs.sh && docker compose up -d --wait")
}

tasks.register<Exec>("apiTest") {
    group = "verification"
    description = "Runs the Newman API suite against a running Jblink (see api-tests/README.md)."
    dependsOn(apiTestInstall, apiTestCoverage)
    mustRunAfter(apiTestStack)
    workingDir = apiTestsDir.asFile
    val args = mutableListOf("node", "run.mjs")
    providers.gradleProperty("apiFolder").orNull?.let { args += listOf("--folder", it) }
    providers.gradleProperty("apiBaseUrl").orNull?.let { args += listOf("--base-url", it) }
    providers.gradleProperty("apiEnv").orNull?.let { args += listOf("--env", file(it).absolutePath) }
    providers.gradleProperty("apiMaxMs").orNull?.let { args += listOf("--max-ms", it) }
    providers.gradleProperty("apiClientCert").orNull?.let { args += listOf("--ssl-client-cert", file(it).absolutePath) }
    providers.gradleProperty("apiClientKey").orNull?.let { args += listOf("--ssl-client-key", file(it).absolutePath) }
    providers.gradleProperty("apiCaCert").orNull?.let { args += listOf("--ssl-extra-ca-certs", file(it).absolutePath) }
    commandLine(args)
    // Always re-run: the result depends on the live stack, not on task inputs.
    outputs.upToDateWhen { false }
}
