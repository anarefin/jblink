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
    // A locally served JWK set and token minting for JWT tests (ticket 12, 10 §4).
    // Nimbus comes with the version Spring Security's JOSE support is built against.
    api("org.springframework.security:spring-security-oauth2-jose")
}
