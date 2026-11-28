plugins { id("ledger.java-conventions") }

dependencies {
    api(project(":ledger-service"))
    api(libs.redisson.starter)
    api(libs.shedlock.spring)
    api(libs.shedlock.redis)
    testImplementation(project(":ledger-test-support"))
    // Redis cut between commit and publish (ticket 13 resilience test, 10 §4).
    testImplementation("org.testcontainers:testcontainers-toxiproxy")
}
