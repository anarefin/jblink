package com.jblink.ledger;

import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.not;

import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import io.restassured.http.ContentType;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

/**
 * The jledger Phase 1 gate: every route removed by tickets 02 to 05 (D-102.x, D-103.x, D-104.x,
 * D-105.x) and by the single-tenant mTLS model of ADR 0005 ({@code /admin/tenants}, {@code
 * /api-keys}) answers 404 {@code GEN_NOT_FOUND} JSON to every authenticated caller: one with every
 * role, and a reader whose role grants nothing on a removed resource. Ticket 05 also removed {@code
 * identity_id} from balances: sending it is an unknown parameter (D-16) and it is never returned.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(LedgerContainersConfiguration.class)
class RemovedRoutesIT {

  @LocalServerPort int port;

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
        Arguments.of("PUT", "/balances/bln_x/identity"),
        // ADR 0005: tenants and API keys (callers are identified by mTLS client certificates)
        Arguments.of("POST", "/admin/tenants"),
        Arguments.of("GET", "/admin/tenants"),
        Arguments.of("GET", "/admin/tenants/tnt_x"),
        Arguments.of("PATCH", "/admin/tenants/tnt_x"),
        Arguments.of("POST", "/api-keys"),
        Arguments.of("GET", "/api-keys"),
        Arguments.of("GET", "/api-keys/api_key_x"),
        Arguments.of("DELETE", "/api-keys/api_key_x"));
  }

  @ParameterizedTest(name = "{0} {1}")
  @MethodSource("removedRoutes")
  void answers404GenNotFoundJsonToACallerWithEveryRole(String method, String path) {
    assertNotFound(TestCallers.ALL, method, path);
  }

  @ParameterizedTest(name = "{0} {1}")
  @MethodSource("removedRoutes")
  void answers404GenNotFoundJsonToAReader(String method, String path) {
    assertNotFound(TestCallers.READER, method, path);
  }

  private void assertNotFound(String caller, String method, String path) {
    TestCallers.as(port, caller)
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
        TestCallers.as(port)
            .body(Map.of("name", "no-identity-" + UUID.randomUUID()))
            .post("/ledgers")
            .then()
            .statusCode(201)
            .extract()
            .path("ledger_id");
    TestCallers.as(port)
        .body(Map.of("ledger_id", ledger, "currency", "USD", "identity_id", "idt_x"))
        .post("/balances")
        .then()
        .statusCode(400)
        .body("error_detail.code", equalTo("BAL_VALIDATION_ERROR"));
    String balance =
        TestCallers.as(port)
            .body(Map.of("ledger_id", ledger, "currency", "USD"))
            .post("/balances")
            .then()
            .statusCode(201)
            .body("$", not(hasKey("identity_id")))
            .extract()
            .path("balance_id");
    TestCallers.as(port)
        .get("/balances/" + balance)
        .then()
        .statusCode(200)
        .body("$", not(hasKey("identity_id")));
  }
}
