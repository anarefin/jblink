package com.jblink.ledger;

import static io.restassured.RestAssured.given;

import io.restassured.http.ContentType;
import io.restassured.path.json.JsonPath;
import java.util.Map;
import java.util.UUID;

/** Creates tenants through the platform-admin API for HTTP integration tests. */
final class TestTenants {

  private TestTenants() {}

  /** A new active tenant: {@code tenant_id} and {@code master_key}. */
  static Map<String, String> create(int port, String platformKey) {
    JsonPath created =
        given()
            .port(port)
            .header("X-Platform-Key", platformKey)
            .contentType(ContentType.JSON)
            .body(Map.of("name", "it-" + UUID.randomUUID()))
            .post("/admin/tenants")
            .then()
            .statusCode(201)
            .extract()
            .jsonPath();
    return Map.of(
        "tenant_id", created.getString("tenant_id"), "master_key", created.getString("master_key"));
  }
}
