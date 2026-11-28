plugins { id("ledger.java-conventions") }

dependencies {
    api(project(":ledger-queue"))
    api(project(":ledger-security"))
    api("org.springframework.boot:spring-boot-starter-restclient")
    api(libs.typesense)
    api(platform(libs.awssdk.bom))
    api(libs.awssdk.s3)
    // aws-kms key provider for PII tokenization (07 §8)
    implementation(libs.awssdk.kms)
    testImplementation(project(":ledger-test-support"))
    testImplementation(libs.wiremock.standalone)
}
