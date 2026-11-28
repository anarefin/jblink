plugins { id("ledger.java-conventions") }

dependencies {
    api(project(":ledger-queue"))
    api(project(":ledger-security"))
    api("org.springframework.boot:spring-boot-starter-restclient")
    api(libs.typesense)
    api(platform(libs.awssdk.bom))
    api(libs.awssdk.s3)
    testImplementation(project(":ledger-test-support"))
    testImplementation(libs.wiremock.standalone)
}
