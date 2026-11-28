plugins { id("ledger.java-conventions") }

dependencies {
    api(project(":ledger-service"))
    api(libs.redisson.starter)
    api(libs.shedlock.spring)
    api(libs.shedlock.redis)
    testImplementation(project(":ledger-test-support"))
}
