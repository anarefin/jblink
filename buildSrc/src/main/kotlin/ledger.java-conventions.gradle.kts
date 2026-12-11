import net.ltgt.gradle.errorprone.CheckSeverity
import net.ltgt.gradle.errorprone.errorprone

plugins {
    `java-library`
    jacoco
    id("com.diffplug.spotless")
    id("net.ltgt.errorprone")
}

val libs = extensions.getByType<VersionCatalogsExtension>().named("libs")

group = "com.jblink.ledger"
version = "0.1.0-SNAPSHOT"

java {
    toolchain { languageVersion = JavaLanguageVersion.of(25) }
}

repositories { mavenCentral() }

dependencies {
    // Enforced so that transitive upgrades (for example ShedLock's spring-data-redis 4.2) never
    // override Boot's managed versions (ruling 11).
    val bootBom = enforcedPlatform("org.springframework.boot:spring-boot-dependencies:${libs.findVersion("spring-boot").get()}")
    api(bootBom)
    annotationProcessor(bootBom)
    testImplementation(bootBom)
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation(libs.findLibrary("jqwik").get())
    testImplementation(libs.findLibrary("archunit").get())
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    errorprone(libs.findLibrary("errorprone-core").get())
    errorprone(libs.findLibrary("nullaway").get())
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

spotless {
    java {
        target("src/**/*.java")
        googleJavaFormat()
        removeUnusedImports()
    }
}
