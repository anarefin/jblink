package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.equalTo;

import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import io.restassured.http.ContentType;
import io.restassured.response.ValidatableResponse;
import io.restassured.specification.RequestSpecification;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

/**
 * Ticket 31 over HTTP (05 §3, 03 §12, 07 §5): {@code GET /balances/{id}/at} and {@code POST
 * /balances-snapshots}. Ports Jblink {@code api/balance_api_test.go} ({@code TestGetBalanceAtTime},
 * {@code TestTakeBalanceSnapshots}) and {@code database/balance_at_time_timezone_test.go}.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.security.platform-admin-key=" + BalanceHistoryIT.PLATFORM_KEY,
      "ledger.tenancy.master-key-bcrypt-cost=4"
    })
@Import(LedgerContainersConfiguration.class)
class BalanceHistoryIT {

  static final String PLATFORM_KEY = "platform-it-key-history-0123456";

  @LocalServerPort int port;

  String master;
  String balance;
  Instant now;

  @BeforeEach
  void tenant() {
    master = TestTenants.create(port, PLATFORM_KEY).get("master_key");
    String ledger =
        as(master)
            .contentType(ContentType.JSON)
            .body(Map.of("name", "history"))
            .post("/ledgers")
            .then()
            .statusCode(201)
            .extract()
            .path("ledger_id");
    balance =
        as(master)
            .contentType(ContentType.JSON)
            .body(Map.of("ledger_id", ledger, "currency", "USD"))
            .post("/balances")
            .then()
            .statusCode(201)
            .extract()
            .path("balance_id");
    now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
  }

  // TestGetBalanceAtTime; TestGetBalanceAtTime_TargetTimeOffset: the cutoff is an instant.
  @Test
  void theBalanceAtAnInstantIsTheSameWhateverOffsetItIsWrittenIn() {
    transfer("@World", balance, 10, now.minus(Duration.ofHours(4)));
    transfer("@World", balance, 5, now.minus(Duration.ofHours(1)));
    transfer(balance, "@Fees", 2, now.minus(Duration.ofHours(3)));
    Instant cutoff = now.minus(Duration.ofHours(2));

    for (String written :
        List.of(
            cutoff.toString(),
            cutoff.atOffset(ZoneOffset.ofHoursMinutes(5, 30)).toString(),
            cutoff.atOffset(ZoneOffset.ofHours(-4)).toString())) {
      at(balance, written, "true")
          .statusCode(200)
          .body("balance.balance_id", equalTo(balance))
          .body("balance.currency", equalTo("USD"))
          .body("balance.credit_balance", equalTo(1000))
          .body("balance.debit_balance", equalTo(200))
          .body("balance.balance", equalTo(800))
          .body("balance.size()", equalTo(5))
          .body("timestamp", equalTo(cutoff.toString()))
          .body("from_source", equalTo(true));
    }
    at(balance, cutoff.toString(), "1").statusCode(200).body("from_source", equalTo(true));
    at(balance, cutoff.toString(), null).statusCode(200).body("from_source", equalTo(false));
  }

  // TestTakeBalanceSnapshots, then the snapshot path agrees with the replay from source.
  @Test
  void snapshotsRunInTheBackgroundAndTheSnapshotPathMatchesTheSource() {
    transfer("@World", balance, 10, null);
    transfer(balance, "@Fees", 3, now.plus(Duration.ofDays(5)));

    as(master)
        .post("/balances-snapshots?batch_size=1")
        .then()
        .statusCode(200)
        .body("message", equalTo("Snapshotting in progress. should be completed shortly"));
    await().atMost(Duration.ofSeconds(10)).until(() -> snapshots(balance) == 1);

    transfer("@World", balance, 4, now.minus(Duration.ofDays(1)));
    String t = now.plus(Duration.ofDays(1)).toString();
    at(balance, t, "false")
        .statusCode(200)
        .body("balance.credit_balance", equalTo(1400))
        .body("balance.debit_balance", equalTo(0));
    at(balance, t, "true")
        .statusCode(200)
        .body("balance.credit_balance", equalTo(1400))
        .body("balance.debit_balance", equalTo(0));
  }

  @Test
  void aMissingOrMalformedTimestampIs400AndAnUnknownBalance404() {
    assertError(
        as(master).get("/balances/" + balance + "/at").then(), 400, "BAL_INVALID_TIMESTAMP");
    assertError(at(balance, "2024-01-01 10:00:00", null), 400, "BAL_INVALID_TIMESTAMP");
    assertError(at(balance, "yesterday", null), 400, "BAL_INVALID_TIMESTAMP");
    assertError(at("bln_missing", now.toString(), null), 404, "BAL_NOT_FOUND");
    String other = TestTenants.create(port, PLATFORM_KEY).get("master_key");
    assertError(
        as(other)
            .queryParam("timestamp", now.toString())
            .get("/balances/" + balance + "/at")
            .then(),
        404,
        "BAL_NOT_FOUND");
  }

  @Test
  void anInvalidBatchSizeIs400() {
    for (String size : List.of("0", "-1", "ten")) {
      assertError(
          as(master).post("/balances-snapshots?batch_size=" + size).then(),
          400,
          "GEN_VALIDATION_ERROR");
    }
  }

  // 07 §5: balances-snapshots is the balances resource; POST needs balances:write.
  @Test
  void snapshottingNeedsBalancesWrite() {
    String reader = apiKey(List.of("balances:read"));
    String writer = apiKey(List.of("balances:write"));

    at(balance, now.toString(), null, reader).statusCode(200);
    assertError(
        as(reader).post("/balances-snapshots").then(), 403, "AUTH_INSUFFICIENT_PERMISSIONS");
    as(writer).post("/balances-snapshots").then().statusCode(200);
  }

  private void transfer(
      String source, String destination, long amount, @Nullable Instant effective) {
    Map<String, Object> body = new HashMap<>();
    body.put("amount", amount);
    body.put("precision", 100);
    body.put("reference", "ref_" + UUID.randomUUID());
    body.put("currency", "USD");
    body.put("source", source);
    body.put("destination", destination);
    body.put("allow_overdraft", true);
    body.put("skip_queue", true);
    body.put("description", "history");
    if (effective != null) {
      body.put("effective_date", effective.toString());
    }
    as(master)
        .contentType(ContentType.JSON)
        .body(body)
        .post("/transactions")
        .then()
        .statusCode(201)
        .body("status", equalTo("APPLIED"));
  }

  private ValidatableResponse at(String id, String timestamp, @Nullable String fromSource) {
    return at(id, timestamp, fromSource, master);
  }

  private ValidatableResponse at(
      String id, String timestamp, @Nullable String fromSource, String key) {
    RequestSpecification request = as(key).queryParam("timestamp", timestamp);
    if (fromSource != null) {
      request = request.queryParam("from_source", fromSource);
    }
    return request.get("/balances/" + id + "/at").then();
  }

  private String apiKey(List<String> scopes) {
    return as(master)
        .contentType(ContentType.JSON)
        .body(
            Map.of(
                "name",
                "history",
                "owner",
                "owner_" + UUID.randomUUID(),
                "scopes",
                scopes,
                "expires_at",
                Instant.now().plus(1, ChronoUnit.DAYS).toString()))
        .post("/api-keys")
        .then()
        .statusCode(201)
        .extract()
        .path("key");
  }

  private RequestSpecification as(String key) {
    return given().port(port).header("X-Jblink-Key", key);
  }

  private static int snapshots(String balanceId) throws SQLException {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps =
            c.prepareStatement(
                "SELECT count(*) FROM ledger.balance_snapshots WHERE balance_id = ?")) {
      ps.setString(1, balanceId);
      try (ResultSet rs = ps.executeQuery()) {
        rs.next();
        return rs.getInt(1);
      }
    }
  }

  private static void assertError(ValidatableResponse response, int status, String code) {
    response
        .statusCode(status)
        .contentType(ContentType.JSON)
        .body("error_detail.code", equalTo(code));
  }
}
