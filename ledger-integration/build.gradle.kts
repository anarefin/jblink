plugins { id("ledger.java-conventions") }

dependencies {
    api(project(":ledger-queue"))
    api(project(":ledger-security"))
    api("org.springframework.boot:spring-boot-starter-restclient")
    // Typesense is reached through the hand-written JDK client (search.TypesenseClient: a raw
    // pass-through of search parameters, ticket 33), so typesense-java and its Jackson 2 are not on
    // the classpath.
    api(platform(libs.awssdk.bom))
    api(libs.awssdk.s3)
    // aws-kms key provider for PII tokenization (07 §8)
    implementation(libs.awssdk.kms)
    testImplementation(project(":ledger-test-support"))
    testImplementation(libs.wiremock.standalone)
}
