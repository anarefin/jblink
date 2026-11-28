plugins {
    `java-library`
    jacoco
    id("com.diffplug.spotless")
}

val libs = extensions.getByType<VersionCatalogsExtension>().named("libs")

group = "com.jblink.ledger"
version = "0.1.0-SNAPSHOT"

java {
    toolchain { languageVersion = JavaLanguageVersion.of(25) }
}

repositories { mavenCentral() }

dependencies {
    val bootBom = platform("org.springframework.boot:spring-boot-dependencies:${libs.findVersion("spring-boot").get()}")
    api(bootBom)
    annotationProcessor(bootBom)
    testImplementation(bootBom)
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation(libs.findLibrary("jqwik").get())
    testImplementation(libs.findLibrary("archunit").get())
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.compilerArgs.addAll(listOf("-parameters", "-Xlint:all,-processing,-serial,-this-escape,-try", "-Werror"))
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform { includeEngines("junit-jupiter", "jqwik") }
    jvmArgs("-XX:+EnableDynamicAgentLoading", "-Xshare:off")
    maxHeapSize = "1g"
    testLogging { events("failed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
    finalizedBy(tasks.named("jacocoTestReport"))
}

spotless {
    java {
        target("src/**/*.java")
        googleJavaFormat()
        removeUnusedImports()
    }
}
