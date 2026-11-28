plugins { id("ledger.java-conventions") }

dependencies {
    api(project(":ledger-common"))
    api("org.springframework.boot:spring-boot-testcontainers")
    api("org.springframework.boot:spring-boot-starter-test")
    api("org.testcontainers:testcontainers-postgresql")
    api("org.testcontainers:testcontainers-junit-jupiter")
    api("org.postgresql:postgresql")
    api("org.flywaydb:flyway-core")
    api("org.flywaydb:flyway-database-postgresql")
}
