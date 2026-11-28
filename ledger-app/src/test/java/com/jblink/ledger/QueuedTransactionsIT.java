package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.startsWith;

import com.jblink.ledger.testsupport.LedgerContainers;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.api.RedissonClient;
import org.redisson.api.stream.StreamMessageId;
import org.redisson.api.stream.StreamRangeArgs;
import org.redisson.client.codec.StringCodec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

/**
 * Ticket 13 over HTTP (03 §3 step 6, TE-1, TE-2, D-13; 04 §3.2). Ports Jblink {@code
 * api/transaction_queue_durability_test.go}: a 201 QUEUED answer has a saved row behind it, and the
 * task reaches the source balance's partition stream.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.security.platform-admin-key=" + QueuedTransactionsIT.PLATFORM_KEY,
      "ledger.tenancy.master-key-bcrypt-cost=4"
    })
@Import(com.jblink.ledger.testsupport.LedgerContainersConfiguration.class)
class QueuedTransactionsIT {

  static final String PLATFORM_KEY = "platform-it-key-queued-0123456789";

  @LocalServerPort int port;
  @Autowired RedissonClient redisson;

  String master;
  String tenantId;
  String ledger;

  @BeforeEach
  void tenant() {
    Map<String, String> created = TestTenants.create(port, PLATFORM_KEY);
    master = created.get("master_key");
    tenantId = created.get("tenant_id");
    ledger =
        as().body(Map.of("name", "ops"))
            .post("/ledgers")
            .then()
            .statusCode(201)
            .extract()
            .path("ledger_id");
  }

  // TestQueuedTransactionIsSavedBeforeAnswer.
  @Test
  void aQueuedTransactionIsSavedBeforeTheAnswer() {
    String src = balance();
    String dst = balance();
    String reference = "durable_" + UUID.randomUUID();

    Response answered =
        as().body(queued(reference, src, dst)).post("/transactions").then().extract().response();

    assertThat(answered.statusCode()).isEqualTo(201);
    String id = answered.path("transaction_id");
    assertThat(answered.<String>path("status")).isEqualTo("QUEUED");
    assertThat(answered.<String>path("meta_data.QUEUED_PARENT_TRANSACTION")).isEqualTo(id);
    assertThat(saved(reference)).containsExactly(id + ":QUEUED");

    // The task reaches the source's partition stream, naming the queue copy and the parent.
    await()
        .atMost(Duration.ofSeconds(10))
        .untilAsserted(() ->
            assertThat(tasks())
                .anySatisfy(t ->
                    assertThat(t)
                        .containsEntry("parent_transaction_id", id)
                        .containsEntry("tenant_id", tenantId)));
  }

  // TestQueuedTransactionDuplicateReferenceConflicts, with D-13: the same body replays the QUEUED
  // parent; a different body conflicts. Neither writes a second row or outbox event.
  @Test
  void aRepeatedReferenceReplaysOrConflicts() {
    String src = balance();
    String dst = balance();
    String reference = "dupqueued_" + UUID.randomUUID();
    String id =
        as().body(queued(reference, src, dst))
            .post("/transactions")
            .then()
            .statusCode(201)
            .extract()
            .path("transaction_id");

    as().body(queued(reference, src, dst))
        .post("/transactions")
        .then()
        .statusCode(200)
        .header("Idempotent-Replayed", "true")
        .body("transaction_id", equalTo(id))
        .body("status", equalTo("QUEUED"));

    Map<String, Object> different = queued(reference, src, dst);
    different.put("amount", 2);
    as().body(different)
        .post("/transactions")
        .then()
        .statusCode(409)
        .body("error_detail.code", equalTo("TXN_IDEMPOTENCY_MISMATCH"))
        .body("error_detail.details.transaction_id", equalTo(id));

    assertThat(saved(reference)).hasSize(1);
    assertThat(enqueueEvents()).isEqualTo(1);
  }

  // TestQueuedTransactionWithUnknownBalanceIsNotAccepted.
  @Test
  void aTransactionWithAnUnknownBalanceIsNotAccepted() {
    String dst = balance();
    String reference = "missingbal_" + UUID.randomUUID();

    as().body(queued(reference, "bln_" + UUID.randomUUID(), dst))
        .post("/transactions")
        .then()
        .statusCode(404)
        .body("error_detail.code", equalTo("BAL_NOT_FOUND"))
        .body("error", startsWith("Balance with ID"));

    assertThat(saved(reference)).isEmpty();
    assertThat(enqueueEvents()).isZero();
  }

  /** Jblink's {@code queuedTransferBody}: no {@code skip_queue}. */
  private static Map<String, Object> queued(String reference, String source, String destination) {
    Map<String, Object> body = new HashMap<>();
    body.put("amount", 1);
    body.put("precision", 100);
    body.put("currency", "USD");
    body.put("reference", reference);
    body.put("description", "queued durability");
    body.put("source", source);
    body.put("destination", destination);
    body.put("allow_overdraft", true);
    return body;
  }

  private List<Map<String, String>> tasks() {
    List<Map<String, String>> all = new ArrayList<>();
    for (int p = 1; p <= 20; p++) {
      all.addAll(
          redisson
              .<String, String>getStream("ledger:q:txn:" + p, StringCodec.INSTANCE)
              .range(StreamRangeArgs.startId(StreamMessageId.MIN).endId(StreamMessageId.MAX))
              .values());
    }
    return all;
  }

  /** {@code transaction_id:status} of rows with exactly {@code reference}. */
  private List<String> saved(String reference) {
    List<String> rows = new ArrayList<>();
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps =
            c.prepareStatement(
                "SELECT transaction_id, status FROM ledger.transactions"
                    + " WHERE tenant_id = ? AND reference = ?")) {
      ps.setString(1, tenantId);
      ps.setString(2, reference);
      try (ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
          rows.add(rs.getString(1) + ":" + rs.getString(2));
        }
      }
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
    return rows;
  }

  private long enqueueEvents() {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps =
            c.prepareStatement(
                "SELECT count(*) FROM ledger.outbox_events"
                    + " WHERE tenant_id = ? AND event_type = 'ENQUEUE'")) {
      ps.setString(1, tenantId);
      try (ResultSet rs = ps.executeQuery()) {
        rs.next();
        return rs.getLong(1);
      }
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  private String balance() {
    return as().body(Map.of("ledger_id", ledger, "currency", "USD"))
        .post("/balances")
        .then()
        .statusCode(201)
        .extract()
        .path("balance_id");
  }

  private RequestSpecification as() {
    return given().port(port).header("X-Jblink-Key", master).contentType(ContentType.JSON);
  }
}
