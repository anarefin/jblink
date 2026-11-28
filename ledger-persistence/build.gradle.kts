plugins { id("ledger.java-conventions") }

dependencies {
    api(project(":ledger-common"))
    api("org.springframework.boot:spring-boot-starter-data-jpa")
    api("org.springframework.boot:spring-boot-starter-flyway")
    runtimeOnly("org.flywaydb:flyway-database-postgresql")
    runtimeOnly("org.postgresql:postgresql")
    testImplementation(project(":ledger-test-support"))
}
