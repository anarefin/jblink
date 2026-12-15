package com.jblink.ledger;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;

import com.jblink.ledger.testsupport.LedgerContainers;
import io.restassured.http.ContentType;
import io.restassured.response.ValidatableResponse;
import io.restassured.specification.RequestSpecification;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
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
 * Ticket 11 over HTTP (05 §5, §6.2, §9, §13; 07 §5; 11 §6). Ports Jblink {@code
 * api/transaction_query_api_test.go} ({@code TestGetAllTransactionsAPI}, {@code
 * TestGetTransactionByID}, {@code TestGetTransactionByReference}, {@code TestFilterTransactions}),
 * the get/filter cases of {@code database/transactions_test.go} and {@code api/metadata_test.go}.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(com.jblink.ledger.testsupport.LedgerContainersConfiguration.class)
class TransactionQueriesIT {

  @LocalServerPort int port;

  /** This test's customer ids: meta_data filters must not match other tests' rows. */
  String c1;

  String c2;
  String ledger;
  String src;
  String dst;
  Map<String, Object> txn;

  @BeforeEach
  void ownLedger() {
    c1 = "c1_" + UUID.randomUUID();
    c2 = "c2_" + UUID.randomUUID();
    ledger =
        as().body(Map.of("name", "ops"))
            .post("/ledgers")
            .then()
            .statusCode(201)
            .extract()
            .path("ledger_id");
    src = balance();
    dst = balance();
    txn = record(src, dst, Map.of("customer_id", c1), 12.5);
  }

  // TestGetTransactionByID: existing (05 §6.2 shape) and nonexistent.
  @Test
  void aTransactionIsReadBackById() {
    String id = (String) txn.get("transaction_id");
    as().get("/transactions/" + id)
        .then()
        .statusCode(200)
        .body("transaction_id", equalTo(id))
        .body("reference", equalTo(txn.get("reference")))
        .body("amount", equalTo(12.5f))
        .body("amount_string", equalTo("12.5"))
        .body("precise_amount", equalTo(1250))
        .body("precision", equalTo(100))
        .body("parent_transaction", equalTo(""))
        .body("hash", equalTo(txn.get("hash")))
        .body("status", equalTo("APPLIED"))
        .body("inflight", equalTo(false))
        .body("skip_queue", equalTo(false))
        .body("overdraft_limit", equalTo(0))
        .body(
            "meta_data",
            equalTo(
                Map.of(
                    "customer_id",
                    c1,
                    "allow_overdraft",
                    true,
                    "JBLINK_GENERATED_BY",
                    TestCallers.ALL)))
        .body("$", not(hasKey("scheduled_for")))
        .body("$", not(hasKey("inflight_expiry_date")))
        .body("$", not(hasKey("chain_hash")))
        .body("$", not(hasKey("request_fingerprint")));
    assertError(as().get("/transactions/txn_nonexistent").then(), 404, "TXN_NOT_FOUND")
        .body("error", equalTo("Transaction with ID 'txn_nonexistent' not found"));
  }

  // 05 §6.2: meta_data.inflight is lifted into the top-level field and removed from meta_data.
  @Test
  void anInflightFlagInMetaDataIsLiftedToTheTopLevel() throws SQLException {
    String id = (String) txn.get("transaction_id");
    superuser(
        "UPDATE ledger.transactions SET meta_data = '{\"inflight\": true}' WHERE transaction_id = ?",
        id);
    as().get("/transactions/" + id)
        .then()
        .statusCode(200)
        .body("inflight", equalTo(true))
        .body("$", not(hasKey("meta_data")));
  }

  // TestGetTransactionByReference; 11 §6: the exact reference, so <ref>_q finds the queue copy.
  @Test
  void aTransactionIsReadBackByItsExactReference() throws SQLException {
    String reference = (String) txn.get("reference");
    String copy = "txn_" + UUID.randomUUID();
    insertChild(copy, (String) txn.get("transaction_id"), reference + "_q");

    as().get("/transactions/reference/" + reference)
        .then()
        .statusCode(200)
        .body("transaction_id", equalTo(txn.get("transaction_id")));
    as().get("/transactions/reference/" + reference + "_q")
        .then()
        .statusCode(200)
        .body("transaction_id", equalTo(copy))
        .body("parent_transaction", equalTo(txn.get("transaction_id")));
    assertError(as().get("/transactions/reference/ref_does_not_exist").then(), 404, "TXN_NOT_FOUND")
        .body("error", equalTo("Transaction with reference 'ref_does_not_exist' not found"));
  }

  // TestGetAllTransactionsAPI: default pagination, bad limit coerced, query filter, malformed
  // filter; database GetAllTransactions null parent and precision on every row (05 §13.1). The
  // database is shared, so the list is narrowed to this test's balance src (every row here has it).
  @Test
  void theListPagesByTwentyWithQueryFilters() throws SQLException {
    for (int i = 0; i < 21; i++) {
      record(src, dst, Map.of(), 1);
    }
    String childRef = "child_ref_" + UUID.randomUUID();
    insertChild("txn_" + UUID.randomUUID(), (String) txn.get("transaction_id"), childRef);

    as().queryParam("balance_id_eq", src)
        .get("/transactions")
        .then()
        .statusCode(200)
        .body("$", hasSize(20))
        .body("precision", everyItem(notNullValue()))
        .body("parent_transaction", everyItem(notNullValue()));
    as().urlEncodingEnabled(false)
        .get("/transactions?limit=abc&offset=-5&balance_id_eq=" + src)
        .then()
        .statusCode(200)
        .body("$", hasSize(20));
    as().get("/transactions?limit=500&balance_id_eq=" + src)
        .then()
        .statusCode(200)
        .body("$", hasSize(23));
    as().get("/transactions?limit=5&offset=20&balance_id_eq=" + src)
        .then()
        .statusCode(200)
        .body("$", hasSize(3));
    as().queryParam("reference_eq", txn.get("reference"))
        .get("/transactions")
        .then()
        .statusCode(200)
        .body("transaction_id", contains(txn.get("transaction_id")))
        .body("[0].parent_transaction", equalTo(""))
        .body("[0].precision", equalTo(100));
    as().queryParam("parent_transaction_eq", txn.get("transaction_id"))
        .get("/transactions")
        .then()
        .statusCode(200)
        .body("reference", contains(childRef));
    as().queryParam("amount_gt", 10)
        .queryParam("balance_id_eq", dst)
        .get("/transactions")
        .then()
        .statusCode(200)
        .body("transaction_id", contains(txn.get("transaction_id")));
    assertError(
            as().get("/transactions?status_eq=APPLIED&logical_operator=xor").then(),
            400,
            "GEN_VALIDATION_ERROR")
        .body("errors", notNullValue());
    assertError(as().get("/transactions?hash_eq=x").then(), 400, "GEN_VALIDATION_ERROR");
  }

  // TestFilterTransactions (all cases); database include count / returns precision / parent.
  @Test
  void theFilterAppliesTheTransactionWhitelist() {
    Map<String, Object> other = record(dst, src, Map.of("customer_id", c2), 3);
    String third = balance();
    record(src, third, Map.of(), 1);

    filter(Map.of("filters", List.of(filt("reference", "eq", txn.get("reference"), null))))
        .statusCode(200)
        .body("transaction_id", contains(txn.get("transaction_id")))
        .body("[0].precision", equalTo(100))
        .body("[0].parent_transaction", equalTo(""));
    filter(
            Map.of(
                "filters",
                List.of(filt("reference", "eq", txn.get("reference"), null)),
                "include_count",
                true))
        .statusCode(200)
        .body("total_count", equalTo(1))
        .body("data", hasSize(1))
        .body("data[0].precision", equalTo(100));
    filter(Map.of("filters", List.of(filt("meta_data.customer_id", "eq", c2, null))))
        .statusCode(200)
        .body("transaction_id", contains(other.get("transaction_id")));
    // balance_id: source = x OR destination = x.
    filter(Map.of("filters", List.of(filt("balance_id", "eq", dst, null))))
        .statusCode(200)
        .body(
            "transaction_id",
            containsInAnyOrder(txn.get("transaction_id"), other.get("transaction_id")));
    filter(Map.of("filters", List.of(filt("balance_id", "in", null, List.of(third)))))
        .statusCode(200)
        .body("$", hasSize(1));
    for (String op : List.of("gt", "like", "between")) {
      assertError(
          filter(Map.of("filters", List.of(filt("balance_id", op, dst, List.of(dst, dst))))),
          400,
          "GEN_VALIDATION_ERROR");
    }
    // logical_operator, sort_by / sort_order.
    filter(
            Map.of(
                "filters",
                List.of(
                    filt("meta_data.customer_id", "eq", c1, null),
                    filt("meta_data.customer_id", "eq", c2, null)),
                "logical_operator",
                "or",
                "sort_by",
                "amount",
                "sort_order",
                "asc"))
        .statusCode(200)
        .body("amount", contains(3, 12.5f));
    filter(Map.of("filters", List.of(filt("status", "in", null, List.of("APPLIED"))), "limit", 2))
        .statusCode(200)
        .body("$", hasSize(2));
    // Malformed JSON body; invalid operator; fields outside the whitelist.
    as().body("{bad").post("/transactions/filter").then().statusCode(400);
    assertError(
        filter(Map.of("filters", List.of(filt("status", "badop", "x", null)))),
        400,
        "GEN_VALIDATION_ERROR");
    for (String field : List.of("hash", "tenant_id", "request_fingerprint", "ledger_id")) {
      assertError(
          filter(Map.of("filters", List.of(filt(field, "eq", "x", null)))),
          400,
          "GEN_VALIDATION_ERROR");
    }
    assertError(filter(Map.of("sort_by", "balance_id")), 400, "GEN_VALIDATION_ERROR");
  }

  // Jblink buildIndicatorCondition: the indicator of either side's balance. @World is shared by
  // every test, so each filter is narrowed to this test's balance src.
  @Test
  void theIndicatorFieldMatchesEitherSidesBalance() {
    Map<String, Object> funded = record("@World", src, Map.of(), 5);
    filter(
            Map.of(
                "filters",
                List.of(
                    filt("indicator", "eq", "@World", null), filt("balance_id", "eq", src, null))))
        .statusCode(200)
        .body("transaction_id", contains(funded.get("transaction_id")));
    filter(
            Map.of(
                "filters",
                List.of(
                    filt("indicator", "isnull", null, null), filt("balance_id", "eq", src, null))))
        .statusCode(200)
        .body(
            "transaction_id",
            containsInAnyOrder(txn.get("transaction_id"), funded.get("transaction_id")));
  }

  // 05 §9, ID-4: merge, server-owned flags, entity errors; api/metadata_test.go.
  @Test
  void metadataIsMergedOverTheStoredKeys() {
    String id = (String) txn.get("transaction_id");
    as().body(
            Map.of(
                "meta_data",
                Map.of(
                    "tag",
                    "vip",
                    "inflight",
                    true,
                    "overdraft_limit",
                    1000,
                    "allow_overdraft",
                    false)))
        .post("/" + id + "/metadata")
        .then()
        .statusCode(200)
        .body(
            "meta_data",
            equalTo(
                Map.of(
                    "customer_id",
                    c1,
                    "allow_overdraft",
                    true,
                    "tag",
                    "vip",
                    "JBLINK_GENERATED_BY",
                    TestCallers.ALL)));
    as().get("/transactions/" + id)
        .then()
        .body("inflight", equalTo(false))
        .body("allow_overdraft", equalTo(true))
        .body("overdraft_limit", equalTo(0))
        .body("meta_data.tag", equalTo("vip"));

    // Every write carries the caller's API-11 stamp, so it is among the stored keys.
    as().body(Map.of("meta_data", Map.of("a", 1)))
        .post("/" + ledger + "/metadata")
        .then()
        .statusCode(200)
        .body("meta_data", equalTo(Map.of("a", 1, "JBLINK_GENERATED_BY", TestCallers.ALL)));
    as().body(Map.of("meta_data", Map.of("b", "x")))
        .post("/" + ledger + "/metadata")
        .then()
        .statusCode(200)
        .body(
            "meta_data", equalTo(Map.of("a", 1, "b", "x", "JBLINK_GENERATED_BY", TestCallers.ALL)));
    as().get("/ledgers/" + ledger)
        .then()
        .body(
            "meta_data", equalTo(Map.of("a", 1, "b", "x", "JBLINK_GENERATED_BY", TestCallers.ALL)));
    as().body(Map.of("meta_data", Map.of("tier", "gold")))
        .post("/" + src + "/metadata")
        .then()
        .statusCode(200)
        .body("meta_data", equalTo(Map.of("tier", "gold", "JBLINK_GENERATED_BY", TestCallers.ALL)));
    as().get("/balances/" + src).then().body("meta_data.tier", equalTo("gold"));
  }

  @Test
  void metadataErrorsUseTheMetaCodes() {
    Map<String, Object> body = Map.of("meta_data", Map.of("k", "v"));
    assertError(as().body(body).post("/bulk_123/metadata").then(), 400, "META_UNSUPPORTED_ENTITY");
    assertError(as().body(body).post("/abc_123/metadata").then(), 400, "META_UNSUPPORTED_ENTITY");
    assertError(as().body(body).post("/txn_/metadata").then(), 400, "META_INVALID_ENTITY_ID");
    assertError(as().body(body).post("/ldg_missing/metadata").then(), 404, "META_ENTITY_NOT_FOUND");
    // api TestUpdateMetadata: missing entity id, invalid JSON, missing meta_data field.
    as().body(body).post("/metadata").then().statusCode(404);
    assertError(
        as().body("invalid json").post("/" + ledger + "/metadata").then(),
        400,
        "GEN_MALFORMED_REQUEST");
    // A metadata update without a meta_data object stays malformed: the API-11 stamp is only
    // added to a meta_data object the caller sent (GeneratedByFilter).
    assertError(
        as().body(Map.of("wrong_field", "value")).post("/" + ledger + "/metadata").then(),
        400,
        "GEN_MALFORMED_REQUEST");
    assertError(
        as().body("{\"meta_data\": {\"n\": 1e999999999}}").post("/" + ledger + "/metadata").then(),
        400,
        "GEN_VALIDATION_ERROR");
  }

  // 07 §5: reads are transactions:read (the filter POST too); metadata is metadata:write, which
  // the poster role has and the reader and ops_recon roles have not.
  @Test
  void rolesGateTheReadsAndTheMetadataPath() {
    String reader = TestCallers.READER;
    String writer = TestCallers.POSTER;
    String id = (String) txn.get("transaction_id");

    as(reader).get("/transactions/" + id).then().statusCode(200);
    as(reader).get("/transactions/reference/" + txn.get("reference")).then().statusCode(200);
    as(reader).get("/transactions").then().statusCode(200);
    as(reader).body(Map.of()).post("/transactions/filter").then().statusCode(200);
    assertError(
        as(reader).body(Map.of("meta_data", Map.of("k", "v"))).post("/" + id + "/metadata").then(),
        403,
        "AUTH_INSUFFICIENT_PERMISSIONS");

    as(writer)
        .body(Map.of("meta_data", Map.of("k", "v")))
        .post("/" + id + "/metadata")
        .then()
        .statusCode(200)
        .body("meta_data.k", equalTo("v"))
        .body("meta_data.JBLINK_GENERATED_BY", notNullValue());
    as(TestCallers.OPS_RECON).get("/transactions/" + id).then().statusCode(200);
    assertError(
        as(TestCallers.OPS_RECON)
            .body(Map.of("meta_data", Map.of("k", "v")))
            .post("/" + id + "/metadata")
            .then(),
        403,
        "AUTH_INSUFFICIENT_PERMISSIONS");
  }

  private Map<String, Object> record(
      String source, String destination, Map<String, Object> meta, Number amount) {
    Map<String, Object> body = new HashMap<>();
    body.put("reference", "ref_" + UUID.randomUUID());
    body.put("description", "payout");
    body.put("currency", "USD");
    body.put("precision", 100);
    body.put("source", source);
    body.put("destination", destination);
    body.put("skip_queue", true);
    body.put("allow_overdraft", true);
    body.put("amount", amount);
    body.put("meta_data", meta);
    return as().body(body)
        .post("/transactions")
        .then()
        .statusCode(201)
        .extract()
        .jsonPath()
        .getMap("$");
  }

  private String balance() {
    return as().body(Map.of("ledger_id", ledger, "currency", "USD"))
        .post("/balances")
        .then()
        .statusCode(201)
        .extract()
        .path("balance_id");
  }

  private void insertChild(String id, String parent, String reference) throws SQLException {
    superuser(
        "INSERT INTO ledger.transactions (transaction_id, parent_transaction, source, destination,"
            + " reference, amount, precise_amount, currency, status, effective_date)"
            + " VALUES (?, ?, ?, ?, ?, 1, 100, 'USD', 'APPLIED', now())",
        id,
        parent,
        src,
        dst,
        reference);
  }

  private ValidatableResponse filter(Map<String, Object> body) {
    return as().body(body).post("/transactions/filter").then();
  }

  private static Map<String, Object> filt(
      String field, String operator, @Nullable Object value, @Nullable List<?> values) {
    Map<String, Object> f = new HashMap<>();
    f.put("field", field);
    f.put("operator", operator);
    if (value != null) {
      f.put("value", value);
    }
    if (values != null) {
      f.put("values", values);
    }
    return f;
  }

  private RequestSpecification as() {
    return as(TestCallers.ALL);
  }

  private RequestSpecification as(String caller) {
    return TestCallers.as(port, caller);
  }

  private static void superuser(String sql, String... args) throws SQLException {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps = c.prepareStatement(sql)) {
      for (int i = 0; i < args.length; i++) {
        ps.setString(i + 1, args[i]);
      }
      ps.executeUpdate();
    }
  }

  private static ValidatableResponse assertError(
      ValidatableResponse response, int status, String code) {
    return response
        .statusCode(status)
        .contentType(ContentType.JSON)
        .body("error_detail.code", equalTo(code));
  }
}
