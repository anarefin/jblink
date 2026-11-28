plugins { id("ledger.java-conventions") }

dependencies {
    api(project(":ledger-persistence"))
    api("org.springframework.boot:spring-boot-starter-validation")
    api("io.micrometer:micrometer-core")
    testImplementation(project(":ledger-test-support"))
}
