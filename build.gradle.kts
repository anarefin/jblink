// Root project: only the Newman API-test tasks live here; modules are configured by the
// ledger.java-conventions plugin in buildSrc.
//
//   ./gradlew apiTestStack apiTest                 # start docker compose, then run every folder
//   ./gradlew apiTest -PapiFolder=07,15            # selected folders (+ the folders they depend on)
//   ./gradlew apiTest -PapiBaseUrl=http://host:5001 -PapiEnv=path/to/env.json -PapiMaxMs=5000
//
// Not part of `check`: the suite needs a running stack. Reports: build/reports/newman/.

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
    description = "Starts docker compose (add -PapiSearch to include the Typesense search profile)."
    val search = providers.gradleProperty("apiSearch").isPresent
    // The profile only starts Typesense; the ledger indexes into it once this points at it.
    if (search) environment("JBLINK_TYPESENSE_DNS", "http://typesense:8108")
    commandLine(
        listOf("docker", "compose") +
            (if (search) listOf("--profile", "search") else emptyList()) +
            listOf("up", "-d", "--wait"),
    )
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
    commandLine(args)
    // Always re-run: the result depends on the live stack, not on task inputs.
    outputs.upToDateWhen { false }
}
