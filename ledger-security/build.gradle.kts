plugins { id("ledger.java-conventions") }

dependencies {
    api(project(":ledger-service"))
    api(project(":ledger-queue"))
    api("org.springframework.boot:spring-boot-starter-security")
    api("org.springframework.boot:spring-boot-starter-security-oauth2-resource-server")
    api("org.springframework.boot:spring-boot-starter-webmvc")
    api(libs.bucket4j.core)
    api(libs.bucket4j.redisson)
    testImplementation(project(":ledger-test-support"))
    testImplementation("org.springframework.boot:spring-boot-starter-security-test")
}
