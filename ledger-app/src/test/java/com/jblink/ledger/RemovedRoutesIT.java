package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.not;

import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import io.restassured.http.ContentType;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

/**
 * The jledger Phase 1 gate: every route removed by tickets 02 to 05 (D-102.x, D-103.x, D-104.x,
 * D-105.x) answers 404 {@code GEN_NOT_FOUND} JSON to every authenticated caller: the master key and
 * an API key, even one whose scopes name no removed resource. Ticket 05 also removed {@code
 * identity_id} from balances: sending it is an unknown parameter (D-16) and it is never returned.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.security.platform-admin-key=" + RemovedRoutesIT.PLATFORM_KEY,
      "ledger.tenancy.master-key-bcrypt-cost=4"
    })
@Import(LedgerContainersConfiguration.class)
class RemovedRoutesIT {

  static final String PLATFORM_KEY = "platform-it-key-removed-gate-01234";

  @LocalServerPort int port;

  String master;
  String apiKey;

  @BeforeEach
  void tenant() {
    master = TestTenants.create(port, PLATFORM_KEY).get("master_key");
    apiKey =
        given()
            .port(port)
            .header("X-Jblink-Key", master)
            .contentType(ContentType.JSON)
            .body(
                Map.of(
                    "name",
                    "removed-routes",
                    "owner",
                    "owner_removed_routes",
                    "scopes",
                    List.of("ledgers:read"),
                    "expires_at",
                    "2099-01-01T00:00:00Z"))
            .post("/api-keys")
            .then()
            .statusCode(201)
            .extract()
            .path("key");
  }

  static Stream<Arguments> removedRoutes() {
    return Stream.of(
        // 02: lineage and backup (D-102.1, D-102.2)
        Arguments.of("GET", "/balances/bln_x/lineage"),
        Arguments.of("GET", "/transactions/txn_x/lineage"),
        Arguments.of("GET", "/backup"),
        Arguments.of("GET", "/backup-s3"),
        // 03: hooks (D-103.2)
        Arguments.of("POST", "/hooks"),
        Arguments.of("GET", "/hooks"),
        Arguments.of("GET", "/hooks/hook_x"),
        Arguments.of("PUT", "/hooks/hook_x"),
        Arguments.of("DELETE", "/hooks/hook_x"),
        // 04: search and accounts (D-104.1, D-104.2)
        Arguments.of("POST", "/search/ledgers"),
        Arguments.of("POST", "/multi-search"),
        Arguments.of("POST", "/search/reindex"),
        Arguments.of("GET", "/search/reindex"),
        Arguments.of("POST", "/accounts"),
        Arguments.of("GET", "/accounts"),
        Arguments.of("GET", "/accounts/acc_x"),
        Arguments.of("POST", "/accounts/filter"),
        Arguments.of("GET", "/mocked-account"),
        // 05: identities, tokenization and the balance identity link (D-105.1)
        Arguments.of("POST", "/identities"),
        Arguments.of("GET", "/identities"),
        Arguments.of("GET", "/identities/idt_x"),
        Arguments.of("PUT", "/identities/idt_x"),
        Arguments.of("DELETE", "/identities/idt_x"),
        Arguments.of("POST", "/identities/filter"),
        Arguments.of("GET", "/identities/idt_x/tokenized-fields"),
        Arguments.of("POST", "/identities/idt_x/tokenize/email_address"),
        Arguments.of("POST", "/identities/idt_x/tokenize"),
        Arguments.of("GET", "/identities/idt_x/detokenize/email_address"),
        Arguments.of("POST", "/identities/idt_x/detokenize"),
        Arguments.of("PUT", "/balances/bln_x/identity"));
  }

  @ParameterizedTest(name = "{0} {1}")
  @MethodSource("removedRoutes")
  void answers404GenNotFoundJsonToTheMasterKey(String method, String path) {
    assertNotFound(master, method, path);
  }

  @ParameterizedTest(name = "{0} {1}")
  @MethodSource("removedRoutes")
  void answers404GenNotFoundJsonToAnApiKey(String method, String path) {
    assertNotFound(apiKey, method, path);
  }

  private void assertNotFound(String key, String method, String path) {
    given()
        .port(port)
        .header("X-Jblink-Key", key)
        .contentType(ContentType.JSON)
        .body("{}")
        .request(method, path)
        .then()
        .statusCode(404)
        .contentType(ContentType.JSON)
        .body("error_detail.code", equalTo("GEN_NOT_FOUND"));
  }

  @Test
  void aBalanceNoLongerAcceptsOrReturnsAnIdentity() {
    String ledger =
        given()
            .port(port)
            .header("X-Jblink-Key", master)
            .contentType(ContentType.JSON)
            .body(Map.of("name", "no-identity"))
            .post("/ledgers")
            .then()
            .statusCode(201)
            .extract()
            .path("ledger_id");
    given()
        .port(port)
        .header("X-Jblink-Key", master)
        .contentType(ContentType.JSON)
        .body(Map.of("ledger_id", ledger, "currency", "USD", "identity_id", "idt_x"))
        .post("/balances")
        .then()
        .statusCode(400)
        .body("error_detail.code", equalTo("BAL_VALIDATION_ERROR"));
    String balance =
        given()
            .port(port)
            .header("X-Jblink-Key", master)
            .contentType(ContentType.JSON)
            .body(Map.of("ledger_id", ledger, "currency", "USD"))
            .post("/balances")
            .then()
            .statusCode(201)
            .body("$", not(hasKey("identity_id")))
            .extract()
            .path("balance_id");
    given()
        .port(port)
        .header("X-Jblink-Key", master)
        .get("/balances/" + balance)
        .then()
        .statusCode(200)
        .body("$", not(hasKey("identity_id")));
  }
}
