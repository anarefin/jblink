plugins { id("ledger.java-conventions") }

dependencies {
    api(project(":ledger-queue"))
    api(project(":ledger-security"))
    api("org.springframework.boot:spring-boot-starter-restclient")
    api(libs.typesense) {
        // Its swagger-annotations 2.0.0 shadows springdoc's swagger-annotations-jakarta (same
        // packages), and springdoc then fails on @ApiResponse (ticket 40).
        exclude(group = "io.swagger.core.v3", module = "swagger-annotations")
    }
    api(platform(libs.awssdk.bom))
    api(libs.awssdk.s3)
    // aws-kms key provider for PII tokenization (07 §8)
    implementation(libs.awssdk.kms)
    testImplementation(project(":ledger-test-support"))
    testImplementation(libs.wiremock.standalone)
}
