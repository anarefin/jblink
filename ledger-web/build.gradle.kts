plugins { id("ledger.java-conventions") }

dependencies {
    api(project(":ledger-integration"))
    api("org.springframework.boot:spring-boot-starter-webmvc")
    api("org.springframework.boot:spring-boot-starter-validation")
    api(libs.springdoc.webmvc)
    api(libs.mapstruct)
    annotationProcessor(libs.mapstruct.processor)
    testImplementation(project(":ledger-test-support"))
    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    testImplementation("org.springframework.boot:spring-boot-starter-security-test")
}
