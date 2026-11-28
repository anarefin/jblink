package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.equalTo;

import com.jblink.ledger.integration.search.SearchSchemaBootstrap;
import com.jblink.ledger.integration.search.StartupReindex;
import com.jblink.ledger.service.domain.SearchCollections;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import com.jblink.ledger.testsupport.TypesenseTestContainer;
import io.restassured.http.ContentType;
import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Ticket 34 end to end against a real Typesense 30.2: the reindex E2E of 10 §4 (drop the
 * collections, reindex, the documents are searchable again with identical content), the API
 * lifecycle (Jblink {@code TestReindexProgressLifecycle}, {@code
 * TestReindexConflictWithTypesense}), tenant isolation (07 §3), the platform admin's all-tenants
 * reindex, the start-up fill of an empty Typesense, and the {@code reindex} CLI command (09 §5).
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.security.platform-admin-key=" + SearchReindexIT.PLATFORM_KEY,
      "ledger.tenancy.master-key-bcrypt-cost=4",
      "ledger.queue.worker.enabled=true",
      "ledger.queue.worker.instance-id=reindex-it",
      "ledger.queue.worker.rebalance-interval=300ms",
      "ledger.search.typesense.api-key=" + TypesenseTestContainer.API_KEY,
      "ledger.search.schema-retry-backoff=200ms",
      "ledger.search.backpressure-retry-interval=200ms"
    })
@Import(LedgerContainersConfiguration.class)
@DirtiesContext
class SearchReindexIT {

  static final String PLATFORM_KEY = "platform-it-key-reindex-012345678";
  static final Duration DONE = Duration.ofSeconds(180);
  static final HttpClient HTTP = HttpClient.newHttpClient();

  @DynamicPropertySource
  static void typesense(DynamicPropertyRegistry registry) {
    registry.add("ledger.search.typesense.url", TypesenseTestContainer::url);
  }

  @LocalServerPort int port;
  @Autowired SearchSchemaBootstrap bootstrap;
  @Autowired StartupReindex startupReindex;

  String tenant;
  String master;
  String reference;

  @BeforeEach
  void tenant() throws Exception {
    if (!bootstrap.completion().get()) {
      await().atMost(DONE).until(bootstrap::runAsLeader);
    }
    // A reindex left running by a previous test of the all-tenants scope would skip tenants.
    awaitAllTenantsIdle();
    Map<String, String> t = TestTenants.create(port, PLATFORM_KEY);
    tenant = t.get("tenant_id");
    master = t.get("master_key");
    reference = seed(master);
    awaitIndexed(tenant, master, reference);
  }

  // 10 §4 reindex E2E.
  @Test
  void droppedCollectionsAreRefilledWithIdenticalContent() {
    Map<String, Map<String, Object>> before = documents(tenant);
    assertThat(before).hasSizeGreaterThanOrEqualTo(5);

    dropCollections();
    assertThat(documents(tenant)).isEmpty();

    as(master)
        .body(Map.of("batch_size", 2))
        .post("/search/reindex")
        .then()
        .statusCode(202)
        .body("message", equalTo("Reindex operation started"))
        .body("progress.status", equalTo("in_progress"))
        .body("progress.batch_size", equalTo(2));
    JsonPath done = awaitFinished(master);
    assertThat(done.getString("status")).isEqualTo("completed");
    assertThat(done.getList("errors")).isNullOrEmpty();

    Map<String, Map<String, Object>> after = documents(tenant);
    assertThat(after).containsAllEntriesOf(before);
    // And searchable through the API again.
    as(master)
        .body(Map.of("q", reference, "query_by", "reference"))
        .post("/search/transactions")
        .then()
        .statusCode(201)
        .body("found", equalTo(1));
  }

  // Jblink TestReindexProgressLifecycle: 404 before a start, the progress afterwards.
  @Test
  void progressIsNotFoundBeforeTheFirstStartAndAvailableAfter() {
    as(master)
        .get("/search/reindex")
        .then()
        .statusCode(404)
        .body("error_detail.code", equalTo("SRCH_REINDEX_NOT_STARTED"));
    as(master).body("{}").post("/search/reindex").then().statusCode(202);
    JsonPath done = awaitFinished(master);
    assertThat(done.getString("status")).isEqualTo("completed");
    assertThat(done.getLong("processed_records")).isGreaterThanOrEqualTo(5);
    assertThat(done.getInt("batch_size")).isEqualTo(1000);
  }

  // 06 §3, Jblink TestReindexConflictWithTypesense: two concurrent starts give one 202 and one 409.
  @Test
  void twoConcurrentStartsGiveOne202AndOne409() throws Exception {
    List<Response> responses = new ArrayList<>();
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      CountDownLatch go = new CountDownLatch(1);
      List<Future<Response>> f = new ArrayList<>();
      for (int i = 0; i < 2; i++) {
        f.add(
            pool.submit(() -> {
              go.await();
              return as(master).body("{}").post("/search/reindex");
            }));
      }
      go.countDown();
      for (Future<Response> r : f) {
        responses.add(r.get());
      }
    }
    assertThat(responses).extracting(Response::statusCode).containsExactlyInAnyOrder(202, 409);
    Response conflict =
        responses.stream().filter(r -> r.statusCode() == 409).findFirst().orElseThrow();
    assertThat(conflict.jsonPath().getString("error_detail.code"))
        .isEqualTo("SRCH_REINDEX_IN_PROGRESS");
    assertThat(conflict.jsonPath().getString("progress.status")).isEqualTo("in_progress");
    awaitFinished(master);
  }

  // 07 §3: tenant A's reindex neither restores tenant B's documents nor shows B any progress.
  @Test
  void aTenantsReindexTouchesNeitherAnotherTenantsDocumentsNorProgress() {
    Map<String, String> b = TestTenants.create(port, PLATFORM_KEY);
    String refB = seed(b.get("master_key"));
    awaitIndexed(b.get("tenant_id"), b.get("master_key"), refB);
    deleteDocuments(tenant);
    deleteDocuments(b.get("tenant_id"));

    as(master).body("{}").post("/search/reindex").then().statusCode(202);
    awaitFinished(master);

    assertThat(documents(tenant)).isNotEmpty();
    assertThat(documents(b.get("tenant_id"))).isEmpty();
    as(b.get("master_key")).get("/search/reindex").then().statusCode(404);
  }

  // 08 §4, 07 §1-§2: the platform admin reindexes every tenant, each under its own context.
  @Test
  void thePlatformAdminReindexesEveryTenant() {
    Map<String, String> b = TestTenants.create(port, PLATFORM_KEY);
    String refB = seed(b.get("master_key"));
    awaitIndexed(b.get("tenant_id"), b.get("master_key"), refB);
    Map<String, Map<String, Object>> beforeA = documents(tenant);
    Map<String, Map<String, Object>> beforeB = documents(b.get("tenant_id"));
    deleteDocuments(tenant);
    deleteDocuments(b.get("tenant_id"));

    admin().body("{}").post("/search/reindex").then().statusCode(202);
    await()
        .atMost(DONE)
        .until(() -> !"in_progress".equals(admin().get("/search/reindex").path("status")));
    admin().get("/search/reindex").then().statusCode(200).body("status", equalTo("completed"));

    assertThat(documents(tenant)).containsAllEntriesOf(beforeA);
    assertThat(documents(b.get("tenant_id"))).containsAllEntriesOf(beforeB);
    // Every document carries its own tenant.
    assertThat(documents(b.get("tenant_id")).values())
        .allMatch(d -> b.get("tenant_id").equals(d.get("tenant_id")));
  }

  // 08 §4: a fresh Typesense while Postgres has data is filled once by the leader.
  @Test
  void anEmptyTypesenseIsFilledAtStartUp() {
    Map<String, Map<String, Object>> before = documents(tenant);
    assertThat(startupReindex.runIfNeeded()).isFalse(); // Typesense has documents.

    dropCollections();
    bootstrap.runAsLeader();
    assertThat(startupReindex.runIfNeeded()).isTrue();

    awaitAllTenantsIdle();
    assertThat(documents(tenant)).containsAllEntriesOf(before);
  }

  // 09 §5: the CLI runs the same job for a tenant, waits, and exits non-zero on failure.
  @Test
  void theReindexCommandRefillsATenantAndFailsForAnUnknownOne() {
    Map<String, Map<String, Object>> before = documents(tenant);
    deleteDocuments(tenant);

    try (ConfigurableApplicationContext cli = cli("--tenant=" + tenant)) {
      assertThat(cli.isActive()).isTrue();
    }
    assertThat(documents(tenant)).containsAllEntriesOf(before);

    assertThatThrownBy(() -> cli("--tenant=tnt_does_not_exist").close())
        .isInstanceOf(com.jblink.ledger.common.exception.NotFoundException.class);
  }

  private ConfigurableApplicationContext cli(String... extra) {
    List<String> args =
        new ArrayList<>(
            List.of(
                "--ledger.command=reindex",
                "--spring.datasource.url=" + LedgerContainers.jdbcUrl(),
                "--spring.datasource.username=" + LedgerContainers.APP_USER,
                "--spring.datasource.password=" + LedgerContainers.APP_PASSWORD,
                "--ledger.datasource.admin.username=" + LedgerContainers.ADMIN_USER,
                "--ledger.datasource.admin.password=" + LedgerContainers.ADMIN_PASSWORD,
                "--spring.data.redis.url=" + LedgerContainers.redisUrl(),
                "--spring.flyway.user=" + LedgerContainers.OWNER_USER,
                "--spring.flyway.password=" + LedgerContainers.OWNER_PASSWORD,
                "--ledger.search.typesense.url=" + TypesenseTestContainer.url(),
                "--ledger.search.typesense.api-key=" + TypesenseTestContainer.API_KEY));
    LedgerContainers.flywayPlaceholders()
        .forEach((k, v) -> args.add("--spring.flyway.placeholders." + k + "=" + v));
    args.addAll(List.of(extra));
    return SpringApplication.run(LedgerApplication.class, args.toArray(String[]::new));
  }

  // --- data ---

  /** A ledger, two balances, an identity and a transfer; returns the transfer's reference. */
  private String seed(String key) {
    String ledger =
        as(key)
            .body(Map.of("name", "reindex-" + UUID.randomUUID()))
            .post("/ledgers")
            .then()
            .statusCode(201)
            .extract()
            .path("ledger_id");
    String src = balance(key, ledger);
    String dst = balance(key, ledger);
    as(key)
        .body(Map.of("identity_type", "individual", "first_name", "Re", "last_name", "Index"))
        .post("/identities")
        .then()
        .statusCode(201);
    String ref = "reindex_" + UUID.randomUUID();
    Map<String, Object> body = new HashMap<>();
    body.put("amount", 12.34);
    body.put("precision", 100);
    body.put("currency", "USD");
    body.put("reference", ref);
    body.put("description", "reindex");
    body.put("source", src);
    body.put("destination", dst);
    body.put("allow_overdraft", true);
    body.put("skip_queue", true);
    as(key).body(body).post("/transactions").then().statusCode(201);
    return ref;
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

  /** Until the outbox has indexed the seed: the transfer, and balances showing it. */
  private void awaitIndexed(String tenantId, String key, String ref) {
    await()
        .atMost(DONE)
        .until(() -> {
          Map<String, Map<String, Object>> docs = documents(tenantId);
          return docs.values().stream().anyMatch(d -> ref.equals(d.get("reference")))
              && docs.values().stream().filter(d -> "-1234".equals(d.get("balance"))).count() == 1
              && docs.values().stream().anyMatch(d -> "Index".equals(d.get("last_name")))
              && docs.values().stream().filter(d -> d.containsKey("name")).count() >= 1;
        });
    // The outbox may still deliver a refresh; let it settle so "before" is final.
    await().pollDelay(Duration.ofMillis(500)).until(() -> true);
  }

  private JsonPath awaitFinished(String key) {
    await()
        .atMost(DONE)
        .until(() -> !"in_progress".equals(as(key).get("/search/reindex").path("status")));
    return as(key).get("/search/reindex").then().statusCode(200).extract().jsonPath();
  }

  private void awaitAllTenantsIdle() {
    await()
        .atMost(DONE)
        .until(() -> {
          Response r = admin().get("/search/reindex");
          return r.statusCode() == 404 || !"in_progress".equals(r.path("status"));
        });
  }

  // --- Typesense, with the admin key ---

  /** Every document of {@code tenantId}, collection-qualified id to document. */
  private static Map<String, Map<String, Object>> documents(String tenantId) {
    Map<String, Map<String, Object>> docs = new HashMap<>();
    for (String c : SearchCollections.ALL) {
      HttpResponse<String> r =
          typesense(
              "GET",
              "/collections/"
                  + c
                  + "/documents/search?q=*&per_page=250&filter_by="
                  + encode("tenant_id:=`" + tenantId + "`"));
      if (r.statusCode() == 404) {
        continue;
      }
      assertThat(r.statusCode()).isEqualTo(200);
      List<Map<String, Object>> hits = JsonPath.from(r.body()).getList("hits.document");
      hits.forEach(d -> docs.put(c + "/" + d.get("id"), d));
    }
    return docs;
  }

  private static void dropCollections() {
    for (String c : SearchCollections.ALL) {
      int status = typesense("DELETE", "/collections/" + c).statusCode();
      assertThat(status).isIn(200, 404);
    }
  }

  private static void deleteDocuments(String tenantId) {
    for (String c : SearchCollections.ALL) {
      typesense(
          "DELETE",
          "/collections/" + c + "/documents?filter_by=" + encode("tenant_id:=`" + tenantId + "`"));
    }
    assertThat(documents(tenantId)).isEmpty();
  }

  private static HttpResponse<String> typesense(String method, String path) {
    try {
      return HTTP.send(
          HttpRequest.newBuilder(URI.create(TypesenseTestContainer.url() + path))
              .header("X-TYPESENSE-API-KEY", TypesenseTestContainer.API_KEY)
              .method(method, HttpRequest.BodyPublishers.noBody())
              .build(),
          HttpResponse.BodyHandlers.ofString());
    } catch (java.io.IOException e) {
      throw new IllegalStateException(e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  private static String encode(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
  }

  private RequestSpecification as(String key) {
    return given().port(port).header("X-Jblink-Key", key).contentType(ContentType.JSON);
  }

  private RequestSpecification admin() {
    return given().port(port).header("X-Platform-Key", PLATFORM_KEY).contentType(ContentType.JSON);
  }
}
