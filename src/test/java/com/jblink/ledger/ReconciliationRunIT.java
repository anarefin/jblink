package com.jblink.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.nullValue;

import com.jblink.ledger.integration.reconciliation.ReconciliationRunner;
import com.jblink.ledger.service.ReconciliationRunService;
import com.jblink.ledger.service.config.ReconciliationProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.restassured.path.json.JsonPath;
import io.restassured.response.ValidatableResponse;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Ticket 36 runs against PostgreSQL and Redis (08 §5.3-5.4, 05 §11, 06 §3) with the worker role
 * off, so each test drives the run itself through the same {@link ReconciliationRunner} code the
 * worker uses. Ports the run scenarios of Jblink {@code reconciliation_test.go} ({@code
 * TestOneToManyReconciliation}, {@code TestOneToManyReconciliationNoMatches}, {@code
 * TestManyToOneReconciliationUsesUploadID}, {@code TestReconciliationEdgeCases}) and the run cases
 * of {@code reconciliation_engine_test.go} (dry run, progress interval, matches with metadata).
 *
 * <p>A run matches against every {@code APPLIED} transaction of the ledger, so the class has a
 * database of its own and each test starts from a ledger without transactions.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.reconciliation.progress-interval=2",
      "ledger.reconciliation.retry-delay=10ms"
    })
class ReconciliationRunIT {

  static final String DATABASE = "app_reconciliation_run_it";

  @TestConfiguration(proxyBeanMethods = false)
  static class Database {
    @Bean
    static DynamicPropertyRegistrar db() {
      return OwnDatabase.registrar(DATABASE);
    }
  }

  @LocalServerPort int port;
  @Autowired ReconciliationRunService runService;
  @Autowired ReconciliationProperties properties;
  @Autowired RedissonClient redisson;
  @Autowired TransactionTemplate tx;
  @Autowired JdbcTemplate jdbc;

  final Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);

  /** Removes the earlier tests' transactions, so that only this test's are candidates. */
  @BeforeEach
  void aLedgerWithoutTransactions() throws SQLException {
    try (Connection c = OwnDatabase.superuser(DATABASE);
        Statement s = c.createStatement()) {
      s.execute("SET session_replication_role = replica");
      s.execute("DELETE FROM ledger.transactions");
    }
  }

  // TestRecon_StartInstantReconciliation_DryRunCompletes /
  // Process_RecordsMatchesUnmatchedAndMetadata:
  // one_to_one with a 1% amount drift: 101 matches 100 (|1| <= 0.01 x 101), 102 does not; each
  // internal transaction is matched at most once.
  @Test
  void oneToOneMatchesWithinDriftOnceEachAndStampsMetadata() {
    String a = internal("100", "salary", Map.of());
    String b = internal("250", "rent", Map.of());
    String rule = rule(crit("amount", "equals", 0.01), crit("date", "equals", 3600));

    String id =
        instant(
            Map.of(
                "strategy",
                "one_to_one",
                "matching_rule_ids",
                List.of(rule),
                "external_transactions",
                List.of(ext("e1", "101"), ext("e2", "100"), ext("e3", "250"), ext("e4", "102.5"))));
    get(id).body("status", equalTo("started")).body("completed_at", nullValue());
    run(id);

    get(id)
        .body("status", equalTo("completed"))
        .body("matched_transactions", equalTo(2))
        .body("unmatched_transactions", equalTo(2))
        .body("is_dry_run", equalTo(false))
        .body("upload_id", matchesPattern("upload_.*"))
        .body("completed_at", matchesPattern(".*Z"));
    JsonPath stampedA = txn(a);
    assertThat(stampedA.getBoolean("meta_data.reconciled")).isTrue();
    assertThat(stampedA.getString("meta_data.reconciliation_id")).isEqualTo(id);
    assertThat(stampedA.getString("meta_data.external_txn_id")).isEqualTo("e1");
    assertThat(stampedA.getString("meta_data.reconciled_at")).matches(".*Z");
    assertThat(stampedA.getDouble("meta_data.reconciliation_amount")).isEqualTo(101.0);
    assertThat(txn(b).getString("meta_data.external_txn_id")).isEqualTo("e3");
  }

  @Test
  void aDriftOfZeroNeedsTheExactAmountAndCurrencyMustAgree() {
    internal("100", "a", Map.of());
    String rule = rule(crit("amount", "equals", 0), crit("currency", "equals", null));
    Map<String, Object> eur = ext("e2", "100");
    eur.put("currency", "EUR");
    String id =
        instant(
            Map.of(
                "matching_rule_ids",
                List.of(rule),
                "external_transactions",
                List.of(ext("e1", "100.01"), eur)));
    run(id);
    get(id).body("matched_transactions", equalTo(0)).body("unmatched_transactions", equalTo(2));
  }

  // TestOneToManyReconciliation: one external matches a group of internals by meta_data.batch_id.
  @Test
  void oneToManyMatchesAGroupBySummedAmount() {
    String p1 = internal("40", "part 1", Map.of("batch_id", "B1"));
    String p2 = internal("60", "part 2", Map.of("batch_id", "B1"));
    internal("100", "other", Map.of("batch_id", "B2-big"));
    internal("70", "not grouped", Map.of());
    String rule = rule(crit("amount", "equals", 0), crit("description", "contains", null));
    Map<String, Object> e = ext("e1", "100");
    e.put("description", "PART 2");

    String id =
        instant(
            Map.of(
                "strategy",
                "one_to_many",
                "grouping_criteria",
                "meta_data.batch_id",
                "matching_rule_ids",
                List.of(rule),
                "external_transactions",
                List.of(e)));
    run(id);

    get(id).body("matched_transactions", equalTo(2)).body("unmatched_transactions", equalTo(0));
    assertThat(txn(p1).getString("meta_data.external_txn_id")).isEqualTo("e1");
    assertThat(txn(p1).getDouble("meta_data.reconciliation_amount")).isEqualTo(40.0);
    assertThat(txn(p2).getDouble("meta_data.reconciliation_amount")).isEqualTo(60.0);
  }

  // TestOneToManyReconciliationNoMatches / TestRecon_OneToManyReportsUnmatchedWhenNoGroupsExist
  @Test
  void oneToManyWithNoMatchingGroupLeavesTheExternalUnmatched() {
    internal("40", "x", Map.of("batch_id", "B1"));
    String id =
        instant(
            Map.of(
                "strategy",
                "one_to_many",
                "grouping_criteria",
                "meta_data.batch_id",
                "matching_rule_ids",
                List.of(rule(crit("amount", "equals", 0))),
                "external_transactions",
                List.of(ext("e1", "300"))));
    run(id);
    get(id).body("matched_transactions", equalTo(0)).body("unmatched_transactions", equalTo(1));
  }

  // TestManyToOneReconciliationUsesUploadID: a group of externals (by reference) matches one
  // internal; another upload's rows never join the group.
  @Test
  void manyToOneMatchesAGroupOfExternalsToOneInternal() {
    String target = internal("100", "settlement", Map.of());
    Map<String, Object> e1 = ext("e1", "30");
    e1.put("reference", "GRP-1");
    Map<String, Object> e2 = ext("e2", "70");
    e2.put("reference", "GRP-1");
    Map<String, Object> e3 = ext("e3", "999");
    e3.put("reference", "GRP-2");
    String rule = rule(crit("amount", "equals", 0));
    // Same reference in a different upload: must not be summed into GRP-1.
    instant(
        Map.of(
            "matching_rule_ids", List.of(rule), "external_transactions", List.of(ext("x", "5"))));

    String id =
        instant(
            Map.of(
                "strategy",
                "many_to_one",
                "grouping_criteria",
                "reference",
                "matching_rule_ids",
                List.of(rule),
                "external_transactions",
                List.of(e1, e2, e3)));
    run(id);

    get(id).body("matched_transactions", equalTo(2)).body("unmatched_transactions", equalTo(1));
    assertThat(txn(target).getString("meta_data.reconciliation_id")).isEqualTo(id);
  }

  // TestRecon_Process_DryRunSkipsPersistence: a dry run counts but leaves metadata untouched.
  @Test
  void aDryRunCountsButLeavesTransactionMetadataUntouched() {
    String a = internal("100", "salary", Map.of("note", "keep"));
    Map<String, Object> before = txn(a).getMap("meta_data");
    String id =
        instant(
            Map.of(
                "dry_run",
                true,
                "matching_rule_ids",
                List.of(rule(crit("amount", "equals", 0))),
                "external_transactions",
                List.of(ext("e1", "100"), ext("e2", "5"))));
    run(id);
    get(id)
        .body("status", equalTo("completed"))
        .body("is_dry_run", equalTo(true))
        .body("matched_transactions", equalTo(1))
        .body("unmatched_transactions", equalTo(1));
    assertThat(txn(a).getMap("meta_data")).isEqualTo(before);
  }

  // TestRecon_Process_SavesProgressAtInterval + resume: the run is killed mid-way (once after a
  // committed checkpoint, once inside an uncommitted step) and a fresh worker finishes it with the
  // same counts as an uninterrupted run, matching no internal transaction twice.
  @Test
  void aRunKilledMidWayResumesFromItsCheckpointWithoutDoubleCounting() {
    for (String amount : new String[] {"10", "20", "30", "40"}) {
      internal(amount, "t" + amount, Map.of());
    }
    List<Map<String, Object>> externals = new ArrayList<>();
    for (String amount : new String[] {"10", "10", "20", "30", "40", "50", "60"}) {
      externals.add(ext("e" + externals.size(), amount));
    }
    String rule = rule(crit("amount", "equals", 0));
    String id =
        instant(Map.of("matching_rule_ids", List.of(rule), "external_transactions", externals));

    assertThat(runService.begin(id)).isTrue();
    assertThat(runService.processNext(id)).isTrue(); // e0, e1 checkpointed
    // Killed inside the next step: its writes roll back with it.
    assertThatThrownBy(() ->
            tx.executeWithoutResult(s -> {
              runService.processNext(id);
              throw new IllegalStateException("killed");
            }))
        .hasMessage("killed");
    get(id).body("status", equalTo("in_progress"));

    run(id);
    get(id)
        .body("status", equalTo("completed"))
        .body("matched_transactions", equalTo(4))
        .body("unmatched_transactions", equalTo(3));
  }

  @Test
  void aRunWhoseStepKeepsFailingIsMarkedFailedAfterTheRetries() {
    String id =
        instant(
            Map.of(
                "strategy",
                "one_to_many",
                "grouping_criteria",
                "meta_data.batch_id",
                "matching_rule_ids",
                List.of(rule(crit("amount", "equals", 0))),
                "external_transactions",
                List.of(ext("e1", "1"))));
    // Corrupt the stored plan so every step fails.
    tx.executeWithoutResult(s ->
        jdbc.update(
            "UPDATE ledger.reconciliations SET grouping_criteria = 'bogus'"
                + " WHERE reconciliation_id = ?",
            id));
    run(id);
    get(id).body("status", equalTo("failed"));
  }

  // --- start errors (06 §3) ---

  @Test
  void startValidatesItsRequest() {
    String rule = rule(crit("amount", "equals", 0));
    error(
            post(
                "/reconciliation/start", Map.of("upload_id", "upload_x", "strategy", "one_to_one")),
            400,
            "RECON_MATCHING_RULES_REQUIRED")
        .body("error", equalTo("matching_rule_ids is required"));
    error(
        post(
            "/reconciliation/start",
            Map.of(
                "upload_id",
                "upload_x",
                "strategy",
                "one_to_one",
                "matching_rule_ids",
                List.of("rule_missing"))),
        404,
        "RECON_RULE_NOT_FOUND");
    error(
        post(
            "/reconciliation/start",
            Map.of(
                "upload_id", "upload_x", "strategy", "fuzzy", "matching_rule_ids", List.of(rule))),
        400,
        "GEN_VALIDATION_ERROR");
    error(
        post(
            "/reconciliation/start",
            Map.of(
                "upload_id",
                "upload_x",
                "strategy",
                "one_to_many",
                "grouping_criteria",
                "meta_data.x; DROP TABLE",
                "matching_rule_ids",
                List.of(rule))),
        400,
        "GEN_VALIDATION_ERROR");
    error(
        post(
            "/reconciliation/start",
            Map.of("strategy", "one_to_one", "matching_rule_ids", List.of(rule))),
        400,
        "GEN_MALFORMED_REQUEST");
  }

  @Test
  void startInstantValidatesItsRequestAndDefaultsTheStrategy() {
    String rule = rule(crit("amount", "equals", 0));
    error(
            post(
                "/reconciliation/start-instant",
                Map.of("matching_rule_ids", List.of(rule), "external_transactions", List.of())),
            400,
            "RECON_EXTERNAL_TXNS_REQUIRED")
        .body("error", equalTo("external_transactions is required"));
    error(
        post(
            "/reconciliation/start-instant",
            Map.of("external_transactions", List.of(ext("e", "1")))),
        400,
        "RECON_MATCHING_RULES_REQUIRED");
    Map<String, Object> noAmount = ext("e", "1");
    noAmount.remove("amount");
    error(
        post(
            "/reconciliation/start-instant",
            Map.of("matching_rule_ids", List.of(rule), "external_transactions", List.of(noAmount))),
        400,
        "GEN_VALIDATION_ERROR");
    error(
        post(
            "/reconciliation/start-instant",
            Map.of(
                "matching_rule_ids",
                List.of(rule),
                "external_transactions",
                List.of(ext("same", "1"), ext("same", "2")))),
        400,
        "GEN_VALIDATION_ERROR");

    internal("7", "x", Map.of());
    String id =
        instant(
            Map.of(
                "matching_rule_ids",
                List.of(rule),
                "external_transactions",
                List.of(ext(null, "7"))));
    assertThat(properties.defaultStrategy()).isEqualTo("one_to_one");
    run(id);
    get(id).body("matched_transactions", equalTo(1));
  }

  // TestGetReconciliation: an unknown id is 404 RECON_NOT_FOUND.
  @Test
  void anUnknownIdIsNotFound() {
    error(TestCallers.as(port).get("/reconciliation/recon_unknown").then(), 404, "RECON_NOT_FOUND")
        .body("error", equalTo("Reconciliation not found"));
  }

  // --- helpers ---

  void run(String id) {
    ReconciliationRunner runner =
        new ReconciliationRunner(runService, properties, redisson, new SimpleMeterRegistry());
    runner.runLocked(id);
  }

  String instant(Map<String, Object> body) {
    return post("/reconciliation/start-instant", body)
        .statusCode(200)
        .body("reconciliation_id", matchesPattern("recon_.*"))
        .extract()
        .path("reconciliation_id");
  }

  ValidatableResponse get(String id) {
    return TestCallers.as(port).get("/reconciliation/" + id).then().statusCode(200);
  }

  JsonPath txn(String id) {
    return TestCallers.as(port)
        .get("/transactions/" + id)
        .then()
        .statusCode(200)
        .extract()
        .jsonPath();
  }

  String internal(String amount, String description, Map<String, Object> meta) {
    Map<String, Object> body = new HashMap<>();
    body.put("amount", new java.math.BigDecimal(amount));
    body.put("precision", 100);
    body.put("currency", "USD");
    body.put("reference", "ref_" + UUID.randomUUID());
    body.put("description", description);
    body.put("source", "@World");
    body.put("destination", "@ReconSink");
    body.put("allow_overdraft", true);
    body.put("skip_queue", true);
    body.put("meta_data", meta);
    return TestCallers.as(port)
        .body(body)
        .post("/transactions")
        .then()
        .statusCode(201)
        .body("status", equalTo("APPLIED"))
        .extract()
        .path("transaction_id");
  }

  Map<String, Object> ext(@Nullable String id, String amount) {
    Map<String, Object> e = new HashMap<>();
    if (id != null) {
      e.put("id", id);
    }
    e.put("amount", new java.math.BigDecimal(amount));
    e.put("currency", "USD");
    e.put("reference", "ext-ref-" + UUID.randomUUID());
    e.put("description", "statement line");
    e.put("date", now.toString());
    e.put("source", "bank");
    return e;
  }

  String rule(Object... criteria) {
    return post(
            "/reconciliation/matching-rules",
            Map.of("name", "rule " + UUID.randomUUID(), "criteria", List.of(criteria)))
        .statusCode(201)
        .extract()
        .path("rule_id");
  }

  static Map<String, Object> crit(String field, String operator, @Nullable Number drift) {
    Map<String, Object> c = new HashMap<>();
    c.put("field", field);
    c.put("operator", operator);
    if (drift != null) {
      c.put("allowable_drift", drift);
    }
    return c;
  }

  ValidatableResponse post(String path, Object body) {
    return TestCallers.as(port).body(body).post(path).then();
  }

  static ValidatableResponse error(ValidatableResponse r, int status, String code) {
    return r.statusCode(status).body("error_detail.code", equalTo(code));
  }
}
