package com.jblink.ledger;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import com.jblink.ledger.integration.webhook.WebhookSigner;
import io.restassured.http.ContentType;
import io.restassured.path.json.JsonPath;
import io.restassured.specification.RequestSpecification;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;

/**
 * Ticket 27 end to end, api and worker in one process with PG, Redis and WireMock as the hook
 * receivers (05 §12, 08 §2, 07 §3, §9, D-12): hooks registered over HTTP fire for a queued
 * transaction (pre when it starts executing, post after it is applied), signed with the tenant
 * secret; a failing hook is called at most {@code retry_count + 1} times within its own {@code
 * timeout}; {@code last_run} and {@code last_success} are recorded; inactive hooks and other
 * tenants' hooks are never called, and a change takes effect on the next transaction.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.security.platform-admin-key=" + HookDeliveryIT.PLATFORM_KEY,
      "ledger.tenancy.master-key-bcrypt-cost=4",
      "ledger.tenancy.at-rest-encryption-key=AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=",
      "ledger.queue.worker.enabled=true",
      "ledger.queue.worker.instance-id=hook-it",
      "ledger.queue.delayed.move-interval=100ms",
      "ledger.hooks.backoff-base=100ms",
      "ledger.hooks.backoff-max=200ms"
    })
@Import({com.jblink.ledger.testsupport.LedgerContainersConfiguration.class, LoopbackOutbound.class})
@DirtiesContext
class HookDeliveryIT {

  static final String PLATFORM_KEY = "platform-it-key-hooks-0123456789abc";
  static final WireMockServer RECEIVER = new WireMockServer(options().dynamicPort());
  static final String OK = "{\"success\":true,\"message\":\"ok\"}";

  static {
    RECEIVER.start();
  }

  @AfterAll
  static void stopReceiver() {
    RECEIVER.stop();
  }

  @LocalServerPort int port;

  record TestTenant(String id, String master, String secret) {}

  // 10 §4: pre and post hooks fire for a queued transaction, signed with the tenant's secret.
  @Test
  void preAndPostHooksFireForAQueuedTransactionSignedWithTheTenantSecret() {
    TestTenant a = tenant("whsec_hooks_a");
    String prePath = answer(200, OK);
    String postPath = answer(200, OK);
    String pre = hook(a, "pre", prePath, "PRE_TRANSACTION", Map.of());
    String post = hook(a, "post", postPath, "POST_TRANSACTION", Map.of());
    String ledger = ledger(a);
    String src = balance(a, ledger);
    String dst = balance(a, ledger);
    String reference = "hk_" + UUID.randomUUID();

    String parent =
        as(a)
            .body(transfer(reference, src, dst))
            .post("/transactions")
            .then()
            .statusCode(201)
            .extract()
            .path("transaction_id");

    LoggedRequest preCall =
        await()
            .atMost(Duration.ofSeconds(30))
            .until(() -> received(prePath), r -> !r.isEmpty())
            .getFirst();
    LoggedRequest postCall =
        await()
            .atMost(Duration.ofSeconds(30))
            .until(() -> received(postPath), r -> !r.isEmpty())
            .getFirst();

    assertSignedBy(preCall, a.secret());
    assertThat(preCall.getHeader("X-Hook-ID")).isEqualTo(pre);
    assertThat(preCall.getHeader("X-Hook-Type")).isEqualTo("PRE_TRANSACTION");
    JsonPath preBody = JsonPath.from(preCall.getBodyAsString());
    assertThat(preBody.getString("hook_type")).isEqualTo("PRE_TRANSACTION");
    assertThat(preBody.getString("timestamp")).isNotBlank();
    assertThat(preBody.getString("data.reference")).isEqualTo(reference + "_q");
    assertThat(preBody.getString("data.parent_transaction")).isEqualTo(parent);
    assertThat(preBody.getString("transaction_id"))
        .isEqualTo(preBody.getString("data.transaction_id"));

    assertSignedBy(postCall, a.secret());
    assertThat(postCall.getHeader("X-Hook-ID")).isEqualTo(post);
    assertThat(postCall.getHeader("X-Hook-Type")).isEqualTo("POST_TRANSACTION");
    JsonPath postBody = JsonPath.from(postCall.getBodyAsString());
    assertThat(postBody.getString("hook_type")).isEqualTo("POST_TRANSACTION");
    assertThat(postBody.getString("data.status")).isEqualTo("APPLIED");
    assertThat(postBody.getString("data.reference")).isEqualTo(reference + "_q");
    assertThat(postBody.getLong("data.precise_amount")).isEqualTo(100L);

    // 08 §2: each successful call records last_run and last_success.
    await()
        .atMost(Duration.ofSeconds(10))
        .untilAsserted(() -> {
          JsonPath stored = get(a, pre);
          assertThat(stored.getString("last_run")).isNotNull();
          assertThat(stored.getString("last_success")).isNotNull();
        });
    // The parent is not executed: post hooks are only called for the applied copy.
    assertThat(received(postPath)).hasSize(1);
    // The hooks' answers never changed the transaction.
    assertThat(
            as(a)
                .get("/transactions/" + parent)
                .then()
                .statusCode(200)
                .extract()
                .path("status")
                .toString())
        .isEqualTo("QUEUED");
  }

  // 08 §2: a failing hook is retried up to its own retry_count, then left; last_success stays
  // unset.
  @Test
  void aFailingHookIsCalledRetryCountPlusOneTimesAndOnlyLastRunIsRecorded() {
    TestTenant a = tenant("whsec_hooks_retry");
    String path = answer(500, "{\"success\":false}");
    String id = hook(a, "failing", path, "POST_TRANSACTION", Map.of("retry_count", 2));

    syncTransfer(a);

    await().atMost(Duration.ofSeconds(20)).until(() -> received(path).size() >= 3);
    await().pollDelay(Duration.ofSeconds(2)).atMost(Duration.ofSeconds(5)).until(() -> true);
    assertThat(received(path)).hasSize(3);
    assertThat(received(path).stream().map(LoggedRequest::getBodyAsString).distinct()).hasSize(1);
    JsonPath stored = get(a, id);
    assertThat(stored.getString("last_run")).isNotNull();
    assertThat(stored.getString("last_success")).isNull();
  }

  // A 2xx answer that does not say success:true is a failed call.
  @Test
  void a2xxWithoutSuccessTrueIsRetriedLikeAFailure() {
    TestTenant a = tenant("whsec_hooks_false");
    String path = answer(200, "{\"success\":false,\"message\":\"declined\"}");
    hook(a, "declines", path, "PRE_TRANSACTION", Map.of("retry_count", 1));

    syncTransfer(a);

    await().atMost(Duration.ofSeconds(20)).until(() -> received(path).size() >= 2);
    await().pollDelay(Duration.ofSeconds(1)).atMost(Duration.ofSeconds(3)).until(() -> true);
    assertThat(received(path)).hasSize(2);
  }

  // Each hook's own timeout: a slower answer counts as a failed call and is retried.
  @Test
  void anAnswerSlowerThanTheHooksTimeoutIsAFailedCall() {
    TestTenant a = tenant("whsec_hooks_slow");
    String path = "/hook/" + UUID.randomUUID();
    RECEIVER.stubFor(
        post(urlPathEqualTo(path))
            .willReturn(aResponse().withStatus(200).withBody(OK).withFixedDelay(2500)));
    String id = hook(a, "slow", path, "POST_TRANSACTION", Map.of("timeout", 1, "retry_count", 1));

    syncTransfer(a);

    await().atMost(Duration.ofSeconds(20)).until(() -> received(path).size() >= 2);
    await()
        .atMost(Duration.ofSeconds(10))
        .untilAsserted(() -> assertThat(get(a, id).getString("last_run")).isNotNull());
    assertThat(get(a, id).getString("last_success")).isNull();
  }

  // 07 §3 and 08 §2: inactive hooks and other tenants' hooks are never called; a change applies to
  // the next transaction.
  @Test
  void inactiveAndOtherTenantsHooksAreNeverCalledAndChangesApplyAtOnce() {
    TestTenant a = tenant("whsec_hooks_iso_a");
    TestTenant b = tenant("whsec_hooks_iso_b");
    String inactivePath = answer(200, OK);
    String otherPath = answer(200, OK);
    String livePath = answer(200, OK);
    hook(a, "inactive", inactivePath, "POST_TRANSACTION", Map.of("active", false));
    hook(b, "other-tenant", otherPath, "POST_TRANSACTION", Map.of());
    String live = hook(a, "live", livePath, "POST_TRANSACTION", Map.of());

    syncTransfer(a);
    await().atMost(Duration.ofSeconds(20)).until(() -> received(livePath).size() >= 1);

    // Deactivate the live hook: the cache is evicted, so the next transaction does not call it.
    as(a)
        .body(
            Map.of(
                "name", "live", "url", url(livePath), "type", "POST_TRANSACTION", "active", false))
        .put("/hooks/" + live)
        .then()
        .statusCode(200);
    syncTransfer(a);
    await().pollDelay(Duration.ofSeconds(3)).atMost(Duration.ofSeconds(5)).until(() -> true);

    assertThat(received(livePath)).hasSize(1);
    assertThat(received(inactivePath)).isEmpty();
    assertThat(received(otherPath)).isEmpty();
  }

  // 05 §12 over HTTP: defaults, bare errors, list by type, delete.
  @Test
  void hooksAreManagedOverHttpWithBareErrors() {
    TestTenant a = tenant("whsec_hooks_crud");
    JsonPath created =
        as(a)
            .body(
                Map.of(
                    "name", "crud", "url", "https://hooks.example/crud", "type", "PRE_TRANSACTION"))
            .post("/hooks")
            .then()
            .statusCode(201)
            .extract()
            .jsonPath();
    String id = created.getString("id");
    assertThat(id).startsWith("hook_");
    assertThat(created.getBoolean("active")).isTrue();
    assertThat(created.getInt("timeout")).isEqualTo(30);
    assertThat(created.getInt("retry_count")).isEqualTo(3);

    JsonPath invalid =
        as(a)
            .body(
                Map.of(
                    "name",
                    "x",
                    "url",
                    "https://h.example",
                    "type",
                    "PRE_TRANSACTION",
                    "retry_count",
                    11))
            .post("/hooks")
            .then()
            .statusCode(400)
            .extract()
            .jsonPath();
    assertThat(invalid.getString("code")).isEqualTo("HOOK_INVALID");
    assertThat(invalid.getString("error_detail.code")).isEqualTo("HOOK_INVALID");
    as(a)
        .body(Map.of("url", "https://h.example", "type", "PRE_TRANSACTION"))
        .post("/hooks")
        .then()
        .statusCode(400);
    as(a)
        .body(
            Map.of(
                "name", "x", "url", "https://h.example", "type", "PRE_TRANSACTION", "timeout", 61))
        .post("/hooks")
        .then()
        .statusCode(400);

    assertThat(
            as(a)
                .get("/hooks?type=PRE_TRANSACTION")
                .then()
                .statusCode(200)
                .extract()
                .jsonPath()
                .getList("id"))
        .containsExactly(id);
    assertThat(
            as(a)
                .get("/hooks?type=POST_TRANSACTION")
                .then()
                .statusCode(200)
                .extract()
                .jsonPath()
                .getList("id"))
        .isEmpty();
    assertThat(
            as(a)
                .delete("/hooks/" + id)
                .then()
                .statusCode(200)
                .extract()
                .path("message")
                .toString())
        .isEqualTo("hook deleted successfully");
    assertThat(as(a).get("/hooks/" + id).then().statusCode(404).extract().path("code").toString())
        .isEqualTo("HOOK_NOT_FOUND");
  }

  private TestTenant tenant(String secret) {
    Map<String, Object> body = new HashMap<>();
    body.put("name", "hooks-" + UUID.randomUUID());
    body.put("webhook_secret", secret);
    JsonPath created =
        given()
            .port(port)
            .header("X-Platform-Key", PLATFORM_KEY)
            .contentType(ContentType.JSON)
            .body(body)
            .post("/admin/tenants")
            .then()
            .statusCode(201)
            .extract()
            .jsonPath();
    return new TestTenant(created.getString("tenant_id"), created.getString("master_key"), secret);
  }

  private String hook(
      TestTenant t, String name, String path, String type, Map<String, Object> extra) {
    Map<String, Object> body = new HashMap<>(extra);
    body.put("name", name);
    body.put("url", url(path));
    body.put("type", type);
    return as(t).body(body).post("/hooks").then().statusCode(201).extract().path("id");
  }

  private JsonPath get(TestTenant t, String hookId) {
    return as(t).get("/hooks/" + hookId).then().statusCode(200).extract().jsonPath();
  }

  private static String answer(int status, String body) {
    String path = "/hook/" + UUID.randomUUID();
    RECEIVER.stubFor(
        post(urlPathEqualTo(path)).willReturn(aResponse().withStatus(status).withBody(body)));
    return path;
  }

  private static String url(String path) {
    return "http://localhost:" + RECEIVER.port() + path;
  }

  private static List<LoggedRequest> received(String path) {
    return RECEIVER.getAllServeEvents().stream()
        .map(e -> e.getRequest())
        .filter(r -> r.getUrl().equals(path))
        .sorted((x, y) -> x.getLoggedDate().compareTo(y.getLoggedDate()))
        .map(LoggedRequest.class::cast)
        .toList();
  }

  private static void assertSignedBy(LoggedRequest request, String secret) {
    String timestamp = request.getHeader(WebhookSigner.TIMESTAMP_HEADER);
    String signature = request.getHeader(WebhookSigner.SIGNATURE_HEADER);
    assertThat(timestamp).isNotBlank();
    assertThat(signature).isNotBlank();
    assertThat(
            WebhookSigner.verify(
                secret, Long.parseLong(timestamp), request.getBodyAsString(), signature))
        .as("signature of %s", request.getUrl())
        .isTrue();
  }

  private void syncTransfer(TestTenant t) {
    String ledger = ledger(t);
    String src = balance(t, ledger);
    String dst = balance(t, ledger);
    Map<String, Object> body = transfer("hk_" + UUID.randomUUID(), src, dst);
    body.put("skip_queue", true);
    as(t).body(body).post("/transactions").then().statusCode(201);
  }

  private String ledger(TestTenant t) {
    return as(t)
        .body(Map.of("name", "ops"))
        .post("/ledgers")
        .then()
        .statusCode(201)
        .extract()
        .path("ledger_id");
  }

  private String balance(TestTenant t, String ledger) {
    return as(t)
        .body(Map.of("ledger_id", ledger, "currency", "USD"))
        .post("/balances")
        .then()
        .statusCode(201)
        .extract()
        .path("balance_id");
  }

  private static Map<String, Object> transfer(String reference, String source, String destination) {
    Map<String, Object> body = new HashMap<>();
    body.put("amount", 1);
    body.put("precision", 100);
    body.put("currency", "USD");
    body.put("reference", reference);
    body.put("description", "hooks");
    body.put("source", source);
    body.put("destination", destination);
    body.put("allow_overdraft", true);
    return body;
  }

  private RequestSpecification as(TestTenant t) {
    return given().port(port).header("X-Jblink-Key", t.master()).contentType(ContentType.JSON);
  }
}
