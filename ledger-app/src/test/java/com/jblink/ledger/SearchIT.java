package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.hasSize;

import com.jblink.ledger.integration.search.SearchSchemaBootstrap;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import com.jblink.ledger.testsupport.TypesenseTestContainer;
import io.restassured.http.ContentType;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Ticket 33 end to end against a real Typesense 30.2 (the compose {@code search} profile's image):
 * committed ledgers, balances and transactions reach Typesense through the outbox and {@code
 * ledger:q:index} (08 §4, D-2), metadata updates refresh them, the search API passes Typesense's
 * answer through (05 §10; Jblink {@code api/search_api_test.go}), and no search of one tenant ever
 * returns another tenant's documents, however its {@code filter_by} is written (10 §5 phase 7).
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.security.platform-admin-key=" + SearchIT.PLATFORM_KEY,
      "ledger.tenancy.master-key-bcrypt-cost=4",
      "ledger.queue.worker.enabled=true",
      "ledger.queue.worker.instance-id=search-it",
      "ledger.queue.worker.rebalance-interval=300ms",
      "ledger.search.typesense.api-key=" + TypesenseTestContainer.API_KEY,
      "ledger.search.schema-retry-backoff=200ms",
      "ledger.search.backpressure-retry-interval=200ms"
    })
@Import(LedgerContainersConfiguration.class)
@DirtiesContext
class SearchIT {

  static final String PLATFORM_KEY = "platform-it-key-search-0123456789";
  static final Duration INDEXED = Duration.ofSeconds(30);

  @DynamicPropertySource
  static void typesense(DynamicPropertyRegistry registry) {
    registry.add("ledger.search.typesense.url", TypesenseTestContainer::url);
  }

  @LocalServerPort int port;
  @Autowired SearchSchemaBootstrap bootstrap;

  String tenant;
  String master;
  String ledger;

  @BeforeEach
  void tenant() throws Exception {
    // Another cached context may hold the leader lock; then migrate here once it is free.
    if (!bootstrap.completion().get()) {
      await().atMost(Duration.ofSeconds(60)).until(bootstrap::runAsLeader);
    }
    Map<String, String> t = TestTenants.create(port, PLATFORM_KEY);
    tenant = t.get("tenant_id");
    master = t.get("master_key");
    ledger = createLedger(master, "ops-" + UUID.randomUUID());
  }

  // 08 §4, D-2: a committed transaction, and its balances, become searchable.
  @Test
  void aCommittedTransactionBecomesSearchable() {
    String src = balance(master, ledger);
    String dst = balance(master, ledger);
    String reference = "search_" + UUID.randomUUID();
    String txn =
        as(master)
            .body(transfer(reference, src, dst, true))
            .post("/transactions")
            .then()
            .statusCode(201)
            .extract()
            .path("transaction_id");

    JsonPath hit =
        awaitOneHit(master, "transactions", Map.of("q", reference, "query_by", "reference"));
    assertThat(hit.getString("hits[0].document.transaction_id")).isEqualTo(txn);
    assertThat(hit.getString("hits[0].document.tenant_id")).isEqualTo(tenant);
    assertThat(hit.getString("hits[0].document.precise_amount")).isEqualTo("1234");
    assertThat(hit.getLong("hits[0].document.precise_amount_sort")).isEqualTo(1234L);
    assertThat(hit.getString("hits[0].document.status")).isEqualTo("APPLIED");

    // The balances were re-read after the write: they show the moved amount.
    await()
        .atMost(INDEXED)
        .untilAsserted(() ->
            assertThat(
                    searchOk(
                            master,
                            "balances",
                            Map.of("q", "*", "filter_by", "balance_id:=`" + src + "`"))
                        .getString("hits[0].document.balance"))
                .isEqualTo("-1234"));
  }

  // A balance naming an identity is indexed with its identity_id (a plain field, no reference).
  @Test
  void aBalanceNamingAnIdentityIsIndexed() {
    String identity =
        as(master)
            .body(Map.of("identity_type", "individual", "first_name", "Bal"))
            .post("/identities")
            .then()
            .statusCode(201)
            .extract()
            .path("identity_id");
    String id =
        as(master)
            .body(Map.of("ledger_id", ledger, "currency", "EUR", "identity_id", identity))
            .post("/balances")
            .then()
            .statusCode(201)
            .extract()
            .path("balance_id");
    awaitOneHit(master, "balances", Map.of("q", "*", "filter_by", "balance_id:=`" + id + "`"));
  }

  // 08 §4 (ticket 29 identities): an identity is indexed on create and update, leaves the index
  // when deleted, and stays invisible to another tenant.
  @Test
  void identitiesAreIndexedUpdatedAndRemoved() {
    String last = "Ident" + UUID.randomUUID().toString().replace("-", "");
    String id =
        as(master)
            .body(Map.of("identity_type", "individual", "first_name", "Ada", "last_name", last))
            .post("/identities")
            .then()
            .statusCode(201)
            .extract()
            .path("identity_id");
    Map<String, Object> byName = Map.of("q", last, "query_by", "last_name");
    JsonPath hit = awaitOneHit(master, "identities", byName);
    assertThat(hit.getString("hits[0].document.identity_id")).isEqualTo(id);
    assertThat(hit.getString("hits[0].document.tenant_id")).isEqualTo(tenant);

    String other = TestTenants.create(port, PLATFORM_KEY).get("master_key");
    assertThat(searchOk(other, "identities", byName).getInt("found")).isZero();

    as(master).body(Map.of("first_name", "Grace")).put("/identities/" + id).then().statusCode(200);
    await()
        .atMost(INDEXED)
        .untilAsserted(() ->
            assertThat(
                    searchOk(master, "identities", byName).getString("hits[0].document.first_name"))
                .isEqualTo("Grace"));

    as(master).delete("/identities/" + id).then().statusCode(org.hamcrest.Matchers.lessThan(300));
    await()
        .atMost(INDEXED)
        .until(() -> searchOk(master, "identities", byName).getInt("found") == 0);
  }

  // 04 §8: a queued transaction's parent and its worker-written copy are both indexed.
  @Test
  void aQueuedTransactionAndItsQueueCopyAreIndexed() {
    String src = balance(master, ledger);
    String dst = balance(master, ledger);
    String reference = "queued_" + UUID.randomUUID();
    as(master)
        .body(transfer(reference, src, dst, false))
        .post("/transactions")
        .then()
        .statusCode(201);
    awaitOneHit(
        master,
        "transactions",
        Map.of("q", "*", "filter_by", "reference:=`" + reference + "_q` && status:=APPLIED"));
    awaitOneHit(
        master,
        "transactions",
        Map.of("q", "*", "filter_by", "reference:=`" + reference + "` && status:=QUEUED"));
  }

  // 05 §9: a metadata update refreshes the indexed document from Postgres.
  @Test
  void aMetadataUpdateRefreshesTheDocument() {
    String name = "meta-" + UUID.randomUUID();
    String id = createLedger(master, name);
    awaitOneHit(master, "ledgers", Map.of("q", name, "query_by", "name"));
    as(master)
        .body(Map.of("meta_data", Map.of("desk", "fx")))
        .post("/" + id + "/metadata")
        .then()
        .statusCode(200);
    await()
        .atMost(INDEXED)
        .untilAsserted(() ->
            assertThat(
                    searchOk(master, "ledgers", Map.of("q", name, "query_by", "name"))
                        .getString("hits[0].document.meta_data.desk"))
                .isEqualTo("fx"));
  }

  // Jblink TestSearchWithTypesense with its request bodies: 201 for a search, 200 for multi-search,
  // Typesense's response shape passed through.
  @Test
  void theSearchContractMatchesJblink() {
    String name = "contract-" + UUID.randomUUID();
    createLedger(master, name);
    awaitOneHit(master, "ledgers", Map.of("q", name, "query_by", "name"));

    as(master)
        .body(fixture("search-ledgers-request.json", name))
        .post("/search/ledgers")
        .then()
        .statusCode(201)
        .contentType(ContentType.JSON)
        .body("found", equalTo(1))
        .body("$", hasKey("hits"))
        .body("$", hasKey("out_of"))
        .body("$", hasKey("page"))
        .body("$", hasKey("request_params"))
        .body("$", hasKey("search_time_ms"))
        .body("hits[0].document.name", equalTo(name));
    as(master)
        .body(fixture("multi-search-request.json", name))
        .post("/multi-search")
        .then()
        .statusCode(200)
        .contentType(ContentType.JSON)
        .body("results", hasSize(1))
        .body("results[0].found", equalTo(1));
  }

  // 06 §3: SRCH_QUERY_INVALID for an unknown collection, a non-JSON body and parameters
  // Typesense refuses.
  @Test
  void invalidSearchesAre400SrchQueryInvalid() {
    invalid(as(master).body(Map.of("q", "*")).post("/search/accounts"));
    invalid(as(master).body("{not json").post("/search/ledgers"));
    invalid(as(master).body(Map.of("q", "x", "query_by", "no_such_field")).post("/search/ledgers"));
    invalid(as(master).body(Map.of("q", "*", "page", List.of(1))).post("/search/ledgers"));
    invalid(as(master).body(Map.of("searches", List.of())).post("/multi-search"));
    invalid(
        as(master)
            .body(Map.of("searches", List.of(Map.of("collection", "accounts", "q", "*"))))
            .post("/multi-search"));
  }

  // 07 §5: search and multi-search need search:read plus the read scope of every collection they
  // touch, so a search-only key cannot read identity PII.
  @Test
  void searchNeedsSearchReadAndTheCollectionsOwnReadScope() {
    String ledgersReader = apiKey(List.of("search:read", "ledgers:read"));
    status(ledgersReader, "/search/ledgers", Map.of("q", "*"), 201);
    status(
        ledgersReader,
        "/multi-search",
        Map.of("searches", List.of(Map.of("collection", "ledgers", "q", "*"))),
        200);

    String searchOnly = apiKey(List.of("search:read"));
    for (String collection : List.of("identities", "ledgers", "balances", "transactions")) {
      forbidden(searchOnly, "/search/" + collection, Map.of("q", "*"));
    }
    forbidden(
        searchOnly,
        "/multi-search",
        Map.of("searches", List.of(Map.of("collection", "identities", "q", "*"))));
    // Every entry of a multi-search is checked, not just the first.
    forbidden(
        ledgersReader,
        "/multi-search",
        Map.of(
            "searches",
            List.of(
                Map.of("collection", "ledgers", "q", "*"),
                Map.of("collection", "identities", "q", "*"))));
    forbidden(ledgersReader, "/search/identities", Map.of("q", "*"));

    String identitiesReader = apiKey(List.of("search:read", "identities:read"));
    status(identitiesReader, "/search/identities", Map.of("q", "*"), 201);
    // The collection scope alone is not enough either.
    status(apiKey(List.of("ledgers:read")), "/search/ledgers", Map.of("q", "*"), 403);
  }

  private void forbidden(String key, String path, Map<String, Object> body) {
    given()
        .port(port)
        .header("X-Jblink-Key", key)
        .contentType(ContentType.JSON)
        .body(body)
        .post(path)
        .then()
        .statusCode(403)
        .body("error_detail.code", equalTo("AUTH_INSUFFICIENT_PERMISSIONS"));
  }

  private void status(String key, String path, Map<String, Object> body, int status) {
    given()
        .port(port)
        .header("X-Jblink-Key", key)
        .contentType(ContentType.JSON)
        .body(body)
        .post(path)
        .then()
        .statusCode(status);
  }

  // 10 §5 phase 7, 07 §3: tenant B never sees tenant A's documents, with or without a hostile
  // filter_by, in a search or a multi-search.
  @Test
  void tenantBNeverSeesTenantADocuments() {
    String shared = "shared-" + UUID.randomUUID();
    String aLedger = createLedger(master, shared);
    String aSrc = balance(master, aLedger);
    String aDst = balance(master, aLedger);
    String aRef = "leak_" + UUID.randomUUID();
    as(master).body(transfer(aRef, aSrc, aDst, true)).post("/transactions").then().statusCode(201);

    Map<String, String> b = TestTenants.create(port, PLATFORM_KEY);
    String bMaster = b.get("master_key");
    String bTenant = b.get("tenant_id");
    String bLedger = createLedger(bMaster, shared);
    awaitOneHit(master, "ledgers", Map.of("q", shared, "query_by", "name"));
    awaitOneHit(bMaster, "ledgers", Map.of("q", shared, "query_by", "name"));
    awaitOneHit(master, "transactions", Map.of("q", aRef, "query_by", "reference"));

    List<Map<String, Object>> hostile =
        List.of(
            Map.of("q", "*"),
            Map.of("q", "*", "filter_by", "tenant_id:=" + tenant),
            Map.of("q", "*", "filter_by", "tenant_id:=`" + tenant + "`"),
            Map.of("q", "*", "filter_by", "id:=`" + aLedger + "` || tenant_id:=" + tenant),
            Map.of("q", "*", "filter_by", "(id:=`" + aSrc + "`) || (tenant_id:!=nobody)"),
            Map.of("q", "*", "filter_by", "id:=`" + aDst + "`"),
            Map.of("q", "*", "facet_by", "tenant_id", "per_page", 250));
    for (String collection : List.of("ledgers", "balances", "transactions")) {
      for (Map<String, Object> params : hostile) {
        JsonPath result = searchOk(bMaster, collection, params);
        assertThat(result.getList("hits.document.tenant_id", String.class))
            .as("%s %s", collection, params)
            .allMatch(bTenant::equals);
        assertThat(result.getList("hits.document.id", String.class))
            .doesNotContain(aLedger, aSrc, aDst);
      }
      Map<String, Object> search = new HashMap<>(hostile.get(3));
      search.put("collection", collection);
      as(bMaster)
          .body(Map.of("searches", List.of(search, Map.of("collection", collection, "q", "*"))))
          .post("/multi-search")
          .then()
          .statusCode(200)
          .body("results.hits.flatten().document.tenant_id", everyItem(equalTo(bTenant)));
    }
    JsonPath own = searchOk(bMaster, "ledgers", Map.of("q", shared, "query_by", "name"));
    assertThat(own.getString("hits[0].document.ledger_id")).isEqualTo(bLedger);
    assertThat(own.getInt("found")).isEqualTo(1);

    // Joins, presets and API-key parameters could reach past the tenant filter: all refused.
    for (Map<String, Object> params :
        List.<Map<String, Object>>of(
            Map.of("q", "*", "include_fields", "$balances(*)"),
            Map.of("q", "*", "include_fields", "*, $ledgers(*)"),
            Map.of("q", "*", "filter_by", "$ledgers(tenant_id:=" + tenant + ")"),
            Map.of("q", "*", "sort_by", "$ledgers(created_at:desc)"),
            Map.of("q", "*", "preset", "anything"),
            Map.of("q", "*", "pinned_hits", aLedger + ":1"),
            Map.of("q", "*", "pinned_hits", aSrc + ":1", "filter_curated_hits", "false"),
            Map.of("q", "*", "hidden_hits", aSrc),
            Map.of("q", "*", "enable_overrides", "true"),
            Map.of("q", "*", "x-typesense-api-key", TypesenseTestContainer.API_KEY))) {
      for (String collection : List.of("ledgers", "balances", "transactions")) {
        invalid(as(bMaster).body(params).post("/search/" + collection));
        Map<String, Object> search = new HashMap<>(params);
        search.put("collection", collection);
        invalid(as(bMaster).body(Map.of("searches", List.of(search))).post("/multi-search"));
      }
    }

    // A filter that could close the tenant group early is refused outright.
    invalid(
        as(bMaster)
            .body(Map.of("q", "*", "filter_by", "name:=x) || (tenant_id:=" + tenant))
            .post("/search/ledgers"));
    invalid(
        as(bMaster)
            .body(
                Map.of(
                    "searches",
                    List.of(
                        Map.of(
                            "collection",
                            "ledgers",
                            "q",
                            "*",
                            "filter_by",
                            "name:=x) || (tenant_id:=" + tenant))))
            .post("/multi-search"));
  }

  private void invalid(Response response) {
    response.then().statusCode(400).body("error_detail.code", equalTo("SRCH_QUERY_INVALID"));
  }

  private JsonPath awaitOneHit(String key, String collection, Map<String, Object> params) {
    return await()
        .atMost(INDEXED)
        .pollInterval(Duration.ofMillis(250))
        .until(() -> searchOk(key, collection, params), r -> r.getInt("found") == 1);
  }

  private JsonPath searchOk(String key, String collection, Map<String, Object> params) {
    return as(key)
        .body(params)
        .post("/search/" + collection)
        .then()
        .statusCode(201)
        .extract()
        .jsonPath();
  }

  private String createLedger(String key, String name) {
    return as(key)
        .body(Map.of("name", name))
        .post("/ledgers")
        .then()
        .statusCode(201)
        .extract()
        .path("ledger_id");
  }

  private String balance(String key, String ledgerId) {
    return as(key)
        .body(Map.of("ledger_id", ledgerId, "currency", "USD"))
        .post("/balances")
        .then()
        .statusCode(201)
        .extract()
        .path("balance_id");
  }

  private String apiKey(List<String> scopes) {
    return as(master)
        .body(
            Map.of(
                "name", "search",
                "owner", "search-it",
                "scopes", scopes,
                "expires_at", "2099-01-01T00:00:00Z"))
        .post("/api-keys")
        .then()
        .statusCode(201)
        .extract()
        .path("key");
  }

  private static Map<String, Object> transfer(
      String reference, String source, String destination, boolean skipQueue) {
    Map<String, Object> body = new HashMap<>();
    body.put("amount", 12.34);
    body.put("precision", 100);
    body.put("currency", "USD");
    body.put("reference", reference);
    body.put("description", "search");
    body.put("source", source);
    body.put("destination", destination);
    body.put("allow_overdraft", true);
    body.put("skip_queue", skipQueue);
    return body;
  }

  private static String fixture(String name, String ledgerName) {
    try (InputStream in = SearchIT.class.getResourceAsStream("/fixtures/jblink/search/" + name)) {
      if (in == null) {
        throw new IllegalStateException("missing fixture " + name);
      }
      return new String(in.readAllBytes(), StandardCharsets.UTF_8)
          .replace("${ledger_name}", ledgerName);
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }

  private RequestSpecification as(String key) {
    return given().port(port).header("X-Jblink-Key", key).contentType(ContentType.JSON);
  }
}
