plugins { id("ledger.java-conventions") }

dependencies {
    api(project(":ledger-persistence"))
    api("org.springframework.boot:spring-boot-starter-validation")
    api("io.micrometer:micrometer-core")
    // bcrypt for tenant master-key hashes (07 §4.3)
    implementation("org.springframework.security:spring-security-crypto")
    testImplementation(project(":ledger-test-support"))
}
