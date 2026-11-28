package com.jblink.ledger;

import static io.restassured.RestAssured.given;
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
import java.time.Instant;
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
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.security.platform-admin-key=" + TransactionQueriesIT.PLATFORM_KEY,
      "ledger.tenancy.master-key-bcrypt-cost=4"
    })
@Import(com.jblink.ledger.testsupport.LedgerContainersConfiguration.class)
class TransactionQueriesIT {

  static final String PLATFORM_KEY = "platform-it-key-txn-queries-0123";

  @LocalServerPort int port;

  String master;
  String tenantId;
  String ledger;
  String src;
  String dst;
  Map<String, Object> txn;

  @BeforeEach
  void tenant() {
    Map<String, String> created = TestTenants.create(port, PLATFORM_KEY);
    master = created.get("master_key");
    tenantId = created.get("tenant_id");
    ledger =
        as(master)
            .body(Map.of("name", "ops"))
            .post("/ledgers")
            .then()
            .statusCode(201)
            .extract()
            .path("ledger_id");
    src = balance();
    dst = balance();
    txn = record(src, dst, Map.of("customer_id", "c1"), 12.5);
  }

  // TestGetTransactionByID: existing (05 §6.2 shape) and nonexistent.
  @Test
  void aTransactionIsReadBackById() {
    String id = (String) txn.get("transaction_id");
    as(master)
        .get("/transactions/" + id)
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
        .body("meta_data", equalTo(Map.of("customer_id", "c1", "allow_overdraft", true)))
        .body("$", not(hasKey("scheduled_for")))
        .body("$", not(hasKey("inflight_expiry_date")))
        .body("$", not(hasKey("chain_hash")))
        .body("$", not(hasKey("request_fingerprint")));
    assertError(as(master).get("/transactions/txn_nonexistent").then(), 404, "TXN_NOT_FOUND")
        .body("error", equalTo("Transaction with ID 'txn_nonexistent' not found"));
  }

  // 05 §6.2: meta_data.inflight is lifted into the top-level field and removed from meta_data.
  @Test
  void anInflightFlagInMetaDataIsLiftedToTheTopLevel() throws SQLException {
    String id = (String) txn.get("transaction_id");
    superuser(
        "UPDATE ledger.transactions SET meta_data = '{\"inflight\": true}' WHERE transaction_id = ?",
        id);
    as(master)
        .get("/transactions/" + id)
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

    as(master)
        .get("/transactions/reference/" + reference)
        .then()
        .statusCode(200)
        .body("transaction_id", equalTo(txn.get("transaction_id")));
    as(master)
        .get("/transactions/reference/" + reference + "_q")
        .then()
        .statusCode(200)
        .body("transaction_id", equalTo(copy))
        .body("parent_transaction", equalTo(txn.get("transaction_id")));
    assertError(
            as(master).get("/transactions/reference/ref_does_not_exist").then(),
            404,
            "TXN_NOT_FOUND")
        .body("error", equalTo("Transaction with reference 'ref_does_not_exist' not found"));
  }

  // RLS: another tenant's transaction does not exist, by id, reference or list.
  @Test
  void anotherTenantSeesNoneOfIt() {
    String other = TestTenants.create(port, PLATFORM_KEY).get("master_key");
    assertError(
        as(other).get("/transactions/" + txn.get("transaction_id")).then(), 404, "TXN_NOT_FOUND");
    assertError(
        as(other).get("/transactions/reference/" + txn.get("reference")).then(),
        404,
        "TXN_NOT_FOUND");
    as(other).get("/transactions").then().statusCode(200).body("$", hasSize(0));
    as(other)
        .body(Map.of("include_count", true))
        .post("/transactions/filter")
        .then()
        .statusCode(200)
        .body("total_count", equalTo(0));
    assertError(
        as(other)
            .body(Map.of("meta_data", Map.of("k", "v")))
            .post("/" + txn.get("transaction_id") + "/metadata")
            .then(),
        404,
        "META_ENTITY_NOT_FOUND");
  }

  // TestGetAllTransactionsAPI: default pagination, bad limit coerced, query filter, malformed
  // filter; database GetAllTransactions null parent and precision on every row (05 §13.1).
  @Test
  void theListPagesByTwentyWithQueryFilters() throws SQLException {
    for (int i = 0; i < 21; i++) {
      record(src, dst, Map.of(), 1);
    }
    insertChild("txn_" + UUID.randomUUID(), (String) txn.get("transaction_id"), "child_ref");

    as(master)
        .get("/transactions")
        .then()
        .statusCode(200)
        .body("$", hasSize(20))
        .body("precision", everyItem(notNullValue()))
        .body("parent_transaction", everyItem(notNullValue()));
    as(master)
        .urlEncodingEnabled(false)
        .get("/transactions?limit=abc&offset=-5")
        .then()
        .statusCode(200)
        .body("$", hasSize(20));
    as(master).get("/transactions?limit=500").then().statusCode(200).body("$", hasSize(23));
    as(master).get("/transactions?limit=5&offset=20").then().statusCode(200).body("$", hasSize(3));
    as(master)
        .queryParam("reference_eq", txn.get("reference"))
        .get("/transactions")
        .then()
        .statusCode(200)
        .body("transaction_id", contains(txn.get("transaction_id")))
        .body("[0].parent_transaction", equalTo(""))
        .body("[0].precision", equalTo(100));
    as(master)
        .queryParam("parent_transaction_eq", txn.get("transaction_id"))
        .get("/transactions")
        .then()
        .statusCode(200)
        .body("reference", contains("child_ref"));
    as(master)
        .queryParam("amount_gt", 10)
        .queryParam("balance_id_eq", dst)
        .get("/transactions")
        .then()
        .statusCode(200)
        .body("transaction_id", contains(txn.get("transaction_id")));
    assertError(
            as(master).get("/transactions?status_eq=APPLIED&logical_operator=xor").then(),
            400,
            "GEN_VALIDATION_ERROR")
        .body("errors", notNullValue());
    assertError(as(master).get("/transactions?hash_eq=x").then(), 400, "GEN_VALIDATION_ERROR");
  }

  // TestFilterTransactions (all cases); database include count / returns precision / parent.
  @Test
  void theFilterAppliesTheTransactionWhitelist() {
    Map<String, Object> other = record(dst, src, Map.of("customer_id", "c2"), 3);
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
    filter(Map.of("filters", List.of(filt("meta_data.customer_id", "eq", "c2", null))))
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
                    filt("meta_data.customer_id", "eq", "c1", null),
                    filt("meta_data.customer_id", "eq", "c2", null)),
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
    as(master).body("{bad").post("/transactions/filter").then().statusCode(400);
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

  // Jblink buildIndicatorCondition: the indicator of either side's balance.
  @Test
  void theIndicatorFieldMatchesEitherSidesBalance() {
    Map<String, Object> funded = record("@World", src, Map.of(), 5);
    filter(Map.of("filters", List.of(filt("indicator", "eq", "@World", null))))
        .statusCode(200)
        .body("transaction_id", contains(funded.get("transaction_id")));
    filter(Map.of("filters", List.of(filt("indicator", "isnull", null, null))))
        .statusCode(200)
        .body(
            "transaction_id",
            containsInAnyOrder(txn.get("transaction_id"), funded.get("transaction_id")));
  }

  // 05 §9, ID-4: merge, server-owned flags, entity errors; api/metadata_test.go.
  @Test
  void metadataIsMergedOverTheStoredKeys() {
    String id = (String) txn.get("transaction_id");
    as(master)
        .body(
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
            equalTo(Map.of("customer_id", "c1", "allow_overdraft", true, "tag", "vip")));
    as(master)
        .get("/transactions/" + id)
        .then()
        .body("inflight", equalTo(false))
        .body("allow_overdraft", equalTo(true))
        .body("overdraft_limit", equalTo(0))
        .body("meta_data.tag", equalTo("vip"));

    as(master)
        .body(Map.of("meta_data", Map.of("a", 1)))
        .post("/" + ledger + "/metadata")
        .then()
        .statusCode(200)
        .body("meta_data", equalTo(Map.of("a", 1)));
    as(master)
        .body(Map.of("meta_data", Map.of("b", "x")))
        .post("/" + ledger + "/metadata")
        .then()
        .statusCode(200)
        .body("meta_data", equalTo(Map.of("a", 1, "b", "x")));
    as(master)
        .get("/ledgers/" + ledger)
        .then()
        .body("meta_data", equalTo(Map.of("a", 1, "b", "x")));
    as(master)
        .body(Map.of("meta_data", Map.of("tier", "gold")))
        .post("/" + src + "/metadata")
        .then()
        .statusCode(200)
        .body("meta_data", equalTo(Map.of("tier", "gold")));
    as(master).get("/balances/" + src).then().body("meta_data.tier", equalTo("gold"));
  }

  @Test
  void metadataErrorsUseTheMetaCodes() {
    Map<String, Object> body = Map.of("meta_data", Map.of("k", "v"));
    assertError(
        as(master).body(body).post("/bulk_123/metadata").then(), 400, "META_UNSUPPORTED_ENTITY");
    assertError(
        as(master).body(body).post("/abc_123/metadata").then(), 400, "META_UNSUPPORTED_ENTITY");
    assertError(as(master).body(body).post("/txn_/metadata").then(), 400, "META_INVALID_ENTITY_ID");
    assertError(
        as(master).body(body).post("/ldg_missing/metadata").then(), 404, "META_ENTITY_NOT_FOUND");
    // api TestUpdateMetadata: missing entity id, invalid JSON, missing meta_data field.
    as(master).body(body).post("/metadata").then().statusCode(404);
    assertError(
        as(master).body("invalid json").post("/" + ledger + "/metadata").then(),
        400,
        "GEN_MALFORMED_REQUEST");
    assertError(
        as(master).body(Map.of("wrong_field", "value")).post("/" + ledger + "/metadata").then(),
        400,
        "GEN_MALFORMED_REQUEST");
    assertError(
        as(master)
            .body("{\"meta_data\": {\"n\": 1e999999999}}")
            .post("/" + ledger + "/metadata")
            .then(),
        400,
        "GEN_VALIDATION_ERROR");
  }

  // 07 §5: reads are transactions:read (the filter POST too); metadata is metadata:write.
  @Test
  void scopesGateTheReadsAndTheMetadataPath() {
    String reader = apiKey(List.of("transactions:read"));
    String writer = apiKey(List.of("metadata:write"));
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
    assertError(as(writer).get("/transactions/" + id).then(), 403, "AUTH_INSUFFICIENT_PERMISSIONS");
  }

  private String apiKey(List<String> scopes) {
    return as(master)
        .body(
            Map.of(
                "name",
                "ci",
                "owner",
                "owner-" + UUID.randomUUID(),
                "scopes",
                scopes,
                "expires_at",
                Instant.now().plusSeconds(86400).toString()))
        .post("/api-keys")
        .then()
        .statusCode(201)
        .extract()
        .path("key");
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
    return as(master)
        .body(body)
        .post("/transactions")
        .then()
        .statusCode(201)
        .extract()
        .jsonPath()
        .getMap("$");
  }

  private String balance() {
    return as(master)
        .body(Map.of("ledger_id", ledger, "currency", "USD"))
        .post("/balances")
        .then()
        .statusCode(201)
        .extract()
        .path("balance_id");
  }

  private void insertChild(String id, String parent, String reference) throws SQLException {
    superuser(
        "INSERT INTO ledger.transactions (tenant_id, transaction_id, parent_transaction, source,"
            + " destination, reference, amount, precise_amount, currency, status, effective_date)"
            + " VALUES (?, ?, ?, ?, ?, ?, 1, 100, 'USD', 'APPLIED', now())",
        tenantId,
        id,
        parent,
        src,
        dst,
        reference);
  }

  private ValidatableResponse filter(Map<String, Object> body) {
    return as(master).body(body).post("/transactions/filter").then();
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

  private RequestSpecification as(String key) {
    return given().port(port).header("X-Jblink-Key", key).contentType(ContentType.JSON);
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
