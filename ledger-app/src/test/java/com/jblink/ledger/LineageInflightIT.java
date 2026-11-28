package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.queue.producer.LineageDispatcher;
import com.jblink.ledger.service.outbox.OutboxEvent;
import com.jblink.ledger.service.outbox.OutboxEventType;
import com.jblink.ledger.testsupport.LedgerContainers;
import io.restassured.http.ContentType;
import io.restassured.path.json.JsonPath;
import io.restassured.specification.RequestSpecification;
import java.io.IOException;
import java.io.InputStream;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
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
import tools.jackson.databind.json.JsonMapper;

/**
 * Ticket 38 end to end (08 §6; 05 §3, §5): lineage through inflight holds and the two lineage
 * endpoints. Ports Jblink {@code TestLineageInflightHold}, {@code TestLineageInflightCommit} and
 * {@code TestLineageInflightVoid} ({@code lineage_integration_test.go}), {@code
 * TestGetBalanceLineage} ({@code api/balance_api_test.go}) and {@code TestGetTransactionLineage}
 * ({@code api/transaction_query_api_test.go}). Amounts are minor units at precision 100.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.security.platform-admin-key=" + LineageInflightIT.PLATFORM_KEY,
      "ledger.tenancy.master-key-bcrypt-cost=4",
      "ledger.outbox.poll-interval=200ms",
      "ledger.outbox.backoff-base=200ms"
    })
@Import(com.jblink.ledger.testsupport.LedgerContainersConfiguration.class)
@DirtiesContext
class LineageInflightIT {

  static final String PLATFORM_KEY = "platform-it-key-lineage-inflight-0123456789";
  static final Duration WAIT = Duration.ofSeconds(30);
  static final JsonMapper JSON = JsonMapper.builder().build();

  @LocalServerPort int port;
  @Autowired LineageDispatcher dispatcher;

  String tenant;
  String master;
  String merchant;

  @BeforeEach
  void tenant() {
    Map<String, String> created = TestTenants.create(port, PLATFORM_KEY);
    tenant = created.get("tenant_id");
    master = created.get("master_key");
    merchant = plainBalance();
  }

  // TestLineageInflightHold + TestLineageInflightCommit + TestLineageInflightVoid: an inflight
  // credit, committed in two parts, then an inflight debit that is voided.
  @Test
  void shadowsFollowAnInflightHoldThroughPartialCommitCommitAndVoid() {
    Tracked alice = tracked("FIFO");
    String hold = inflight("@world", alice.balanceId(), 100, "stripe");

    // Hold: the shadow transaction is INFLIGHT, the shadow balance holds it as inflight debit.
    JsonPath shadowTxn = byReference(reference(hold) + "_shadow_stripe");
    assertThat(shadowTxn.getString("status")).isEqualTo("INFLIGHT");
    String shadow = shadow(alice, "stripe");
    awaitBalance(shadow, "inflight_debit_balance", 10000);
    assertThat(field(shadow, "debit_balance")).isZero();
    assertThat(field(aggregate(alice), "inflight_credit_balance")).isEqualTo(10000);
    assertThat(provider(alice, "stripe")).containsEntry("amount", 0).containsEntry("available", 0);

    // Partial commit of 40: the shadow commits 40.
    commit(hold, 40);
    awaitBalance(shadow, "debit_balance", 4000);
    assertThat(field(shadow, "inflight_debit_balance")).isEqualTo(6000);
    assertThat(provider(alice, "stripe"))
        .containsEntry("amount", 4000)
        .containsEntry("available", 4000)
        .containsEntry("spent", 0);

    // Commit of the rest: the shadow commits the remaining 60.
    commit(hold, null);
    awaitBalance(shadow, "debit_balance", 10000);
    assertThat(field(shadow, "inflight_debit_balance")).isZero();
    assertThat(field(aggregate(alice), "balance")).isEqualTo(10000);
    JsonPath lineage = balanceLineage(alice.balanceId());
    assertThat(lineage.getLong("total_with_lineage")).isEqualTo(10000);
    assertThat(lineage.getString("aggregate_balance_id")).isEqualTo(aggregate(alice));

    // A separate debit hold reserves stripe funds as an inflight release, then is voided.
    String debit = inflight(alice.balanceId(), merchant, 30, null);
    awaitBalance(shadow, "inflight_credit_balance", 3000);
    assertThat(provider(alice, "stripe"))
        .containsEntry("spent", 0)
        .containsEntry("available", 10000);
    voidHold(debit);
    awaitBalance(shadow, "inflight_credit_balance", 0);
    assertThat(field(shadow, "credit_balance")).isZero();
    assertThat(provider(alice, "stripe"))
        .containsEntry("amount", 10000)
        .containsEntry("available", 10000)
        .containsEntry("spent", 0);
    assertThat(field(aggregate(alice), "inflight_debit_balance")).isZero();
  }

  // A debit hold over two providers (FIFO) committed in part spends the oldest lot first, and the
  // rest of the hold is released by a void.
  @Test
  void aPartlyCommittedDebitHoldSpendsByTheStrategyAndAVoidReleasesTheRest() {
    Tracked alice = tracked("FIFO");
    deposit(alice, "stripe", 50);
    deposit(alice, "paypal", 30);

    String hold = inflight(alice.balanceId(), merchant, 70, null);
    awaitBalance(shadow(alice, "paypal"), "inflight_credit_balance", 2000);
    commit(hold, 60);
    awaitBalance(shadow(alice, "paypal"), "credit_balance", 1000);
    assertThat(field(shadow(alice, "stripe"), "credit_balance")).isEqualTo(5000);
    assertThat(provider(alice, "stripe"))
        .containsEntry("spent", 5000)
        .containsEntry("available", 0);
    assertThat(provider(alice, "paypal"))
        .containsEntry("spent", 1000)
        .containsEntry("available", 2000);

    voidHold(hold);
    awaitBalance(shadow(alice, "paypal"), "inflight_credit_balance", 0);
    assertThat(field(shadow(alice, "paypal"), "credit_balance")).isEqualTo(1000);
    assertThat(balanceLineage(alice.balanceId()).getLong("total_with_lineage")).isEqualTo(2000);
  }

  // TestInflightTransactionNeedsShadowWork: a hold with no lineage gets no shadow work.
  @Test
  void aHoldWithoutLineageWritesNoShadowWork() {
    String hold = inflight("@world", merchant, 10, null);
    String commit = commit(hold, 4);
    voidHold(hold);
    assertThat(
            query(
                "SELECT id FROM ledger.outbox_events WHERE tenant_id = ? AND event_type = 'LINEAGE'"
                    + " AND aggregate_id = ?",
                tenant,
                hold))
        .isEmpty();
    assertThat(commit).isNotBlank();
  }

  // A shadow commit delivered twice commits once (CG-3).
  @Test
  void aRedeliveredShadowCommitAppliesOnce() {
    Tracked alice = tracked("FIFO");
    String hold = inflight("@world", alice.balanceId(), 100, "stripe");
    byReference(reference(hold) + "_shadow_stripe");
    String commit = commit(hold, 25);
    String shadow = shadow(alice, "stripe");
    awaitBalance(shadow, "debit_balance", 2500);

    OutboxEvent event = shadowEvent(hold + "_" + commit + "_shadow_commit");
    assertThat(event.payload())
        .containsEntry("lineage_type", "shadow_commit")
        .containsEntry("transaction_id", hold)
        .containsEntry("commit_id", commit);
    redeliver(event);
    redeliver(event);
    assertThat(field(shadow, "debit_balance")).isEqualTo(2500);
    assertThat(field(shadow, "inflight_debit_balance")).isEqualTo(7500);
  }

  // The parent's commit arrives while the shadows are not created yet: the event is retried, not
  // dropped, and commits once the shadow exists.
  @Test
  void aShadowCommitBeforeTheShadowExistsIsRetried() {
    Tracked alice = tracked("FIFO");
    String provider = "held" + UUID.randomUUID().toString().substring(0, 8);
    // Every LINEAGE event of this provider is held back (leased) as if not delivered yet.
    execute(
        "CREATE OR REPLACE FUNCTION ledger.it_hold_lineage() RETURNS trigger AS $$ BEGIN"
            + " IF NEW.event_type = 'LINEAGE' AND NEW.payload->>'provider' = '"
            + provider
            + "' THEN NEW.locked_until := now() + interval '1 hour'; END IF; RETURN NEW; END $$"
            + " LANGUAGE plpgsql");
    execute(
        "CREATE OR REPLACE TRIGGER it_hold_lineage BEFORE INSERT ON ledger.outbox_events"
            + " FOR EACH ROW EXECUTE FUNCTION ledger.it_hold_lineage()");
    String hold;
    String commit;
    try {
      hold = inflight("@world", alice.balanceId(), 100, provider);
      commit = commit(hold, 100);
    } finally {
      execute("DROP TRIGGER IF EXISTS it_hold_lineage ON ledger.outbox_events");
    }
    OutboxEvent event = shadowEvent(hold + "_" + commit + "_shadow_commit");
    assertThat(event.payload()).containsEntry("final", true);

    // The shadow does not exist yet: the shadow commit fails, to be retried, rather than drop.
    OutboxEvent early = event;
    org.assertj.core.api.Assertions.assertThatThrownBy(() -> redeliver(early))
        .hasMessageContaining("pending");

    // The original's event is delivered: the shadow is posted INFLIGHT, then the retry commits it.
    release(hold);
    String shadow = shadow(alice, provider);
    awaitBalance(shadow, "inflight_debit_balance", 10000);
    redeliver(event);
    assertThat(field(shadow, "debit_balance")).isEqualTo(10000);
    assertThat(field(shadow, "inflight_debit_balance")).isZero();

    // The relay's own delivery of the same event changes nothing.
    release(hold + "_" + commit + "_shadow_commit");
    await()
        .atMost(WAIT)
        .until(() ->
            query(
                    "SELECT status FROM ledger.outbox_events WHERE tenant_id = ? AND dedup_key = ?",
                    tenant,
                    hold + "_" + commit + "_shadow_commit")
                .equals(List.of("completed")));
    assertThat(field(shadow, "debit_balance")).isEqualTo(10000);
  }

  private void release(String dedupKey) {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps =
            c.prepareStatement(
                "UPDATE ledger.outbox_events SET locked_until = NULL"
                    + " WHERE tenant_id = ? AND dedup_key = ?")) {
      ps.setString(1, tenant);
      ps.setString(2, dedupKey);
      ps.executeUpdate();
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  // ------------------------------------------------------------------- endpoints

  @Test
  void balanceLineageMatchesTheJblinkContract() {
    Tracked alice = tracked("FIFO");
    deposit(alice, "stripe", 100);

    Map<String, Object> body = balanceLineage(alice.balanceId()).getMap("$");
    Map<String, Object> fixture = fixture("balance-lineage-response.json");
    assertThat(body).containsOnlyKeys(fixture.keySet());
    @SuppressWarnings("unchecked")
    Map<String, Object> provider = ((List<Map<String, Object>>) body.get("providers")).getFirst();
    @SuppressWarnings("unchecked")
    Map<String, Object> fixtureProvider =
        ((List<Map<String, Object>>) fixture.get("providers")).getFirst();
    assertThat(provider).containsOnlyKeys(fixtureProvider.keySet());
    assertThat(body)
        .containsEntry("balance_id", alice.balanceId())
        .containsEntry("total_with_lineage", 10000)
        .containsEntry("aggregate_balance_id", aggregate(alice));
    assertThat(provider)
        .containsEntry("provider", "stripe")
        .containsEntry("amount", 10000)
        .containsEntry("available", 10000)
        .containsEntry("spent", 0)
        .containsEntry("shadow_balance_id", shadow(alice, "stripe"));
  }

  @Test
  void transactionLineageMatchesTheJblinkContract() {
    Tracked alice = tracked("FIFO");
    deposit(alice, "stripe", 100);
    String payment = pay(alice.balanceId(), merchant, 30);
    String release =
        byReference(reference(payment) + "_release_stripe").getString("transaction_id");

    JsonPath lineage =
        await()
            .atMost(WAIT)
            .until(
                () ->
                    as().get("/transactions/" + payment + "/lineage")
                        .then()
                        .statusCode(200)
                        .extract()
                        .jsonPath(),
                j -> j.getList("fund_allocation") != null);
    Map<String, Object> fixture = fixture("transaction-lineage-response.json");
    assertThat(lineage.getMap("$")).containsOnlyKeys(fixture.keySet());
    assertThat(lineage.getString("transaction_id")).isEqualTo(payment);
    assertThat(lineage.getString("fund_allocation[0].provider")).isEqualTo("stripe");
    assertThat(lineage.getLong("fund_allocation[0].amount")).isEqualTo(3000);
    assertThat(lineage.getList("shadow_transactions.transaction_id", String.class))
        .containsExactly(release);
    assertThat(lineage.getString("shadow_transactions[0].meta_data._shadow_for"))
        .isEqualTo(payment);

    // A transaction without lineage has no allocation and no shadows.
    String plain = pay("@world", merchant, 1);
    JsonPath none =
        as().get("/transactions/" + plain + "/lineage").then().statusCode(200).extract().jsonPath();
    assertThat(none.getString("transaction_id")).isEqualTo(plain);
    assertThat(none.getList("shadow_transactions")).isEmpty();
    assertThat(none.getMap("$")).doesNotContainKey("fund_allocation");
  }

  @Test
  void unknownIdsAreNotFoundAndAnUntrackedBalanceIsABadRequest() {
    as().get("/balances/bln_" + UUID.randomUUID() + "/lineage")
        .then()
        .statusCode(404)
        .body("error_detail.code", org.hamcrest.Matchers.equalTo("BAL_NOT_FOUND"));
    as().get("/transactions/txn_" + UUID.randomUUID() + "/lineage")
        .then()
        .statusCode(404)
        .body("error_detail.code", org.hamcrest.Matchers.equalTo("TXN_NOT_FOUND"));
    as().get("/balances/" + merchant + "/lineage").then().statusCode(400);
  }

  @Test
  void theEndpointsNeedReadScopeAndShowOnlyTheCallersTenant() {
    Tracked alice = tracked("FIFO");
    String credit = deposit(alice, "stripe", 10);

    String transactionsOnly = apiKey(List.of("transactions:read"));
    String balancesOnly = apiKey(List.of("balances:read"));
    with(transactionsOnly)
        .get("/balances/" + alice.balanceId() + "/lineage")
        .then()
        .statusCode(403);
    with(balancesOnly).get("/transactions/" + credit + "/lineage").then().statusCode(403);
    with(balancesOnly).get("/balances/" + alice.balanceId() + "/lineage").then().statusCode(200);
    with(transactionsOnly).get("/transactions/" + credit + "/lineage").then().statusCode(200);

    Map<String, String> other = TestTenants.create(port, PLATFORM_KEY);
    given()
        .port(port)
        .header("X-Jblink-Key", other.get("master_key"))
        .get("/balances/" + alice.balanceId() + "/lineage")
        .then()
        .statusCode(404);
    given()
        .port(port)
        .header("X-Jblink-Key", other.get("master_key"))
        .get("/transactions/" + credit + "/lineage")
        .then()
        .statusCode(404);
  }

  // ---------------------------------------------------------------- helpers

  record Tracked(String balanceId, String identityId) {}

  private Tracked tracked(String strategy) {
    String identity =
        as().body(Map.of("first_name", "Lineage"))
            .post("/identities")
            .then()
            .statusCode(201)
            .extract()
            .path("identity_id");
    String balance =
        as().body(
                Map.of(
                    "ledger_id",
                    "general_ledger_id",
                    "currency",
                    "USD",
                    "identity_id",
                    identity,
                    "track_fund_lineage",
                    true,
                    "allocation_strategy",
                    strategy))
            .post("/balances")
            .then()
            .statusCode(201)
            .extract()
            .path("balance_id");
    return new Tracked(balance, identity);
  }

  private String plainBalance() {
    return as().body(Map.of("ledger_id", "general_ledger_id", "currency", "USD"))
        .post("/balances")
        .then()
        .statusCode(201)
        .extract()
        .path("balance_id");
  }

  private String deposit(Tracked to, String provider, long amount) {
    String reference = provider + "_dep_" + UUID.randomUUID();
    Map<String, Object> body = transfer(reference, "@world", to.balanceId(), amount);
    body.put("meta_data", Map.of("JBLINK_LINEAGE_PROVIDER", provider));
    String id =
        as().body(body)
            .post("/transactions")
            .then()
            .statusCode(201)
            .extract()
            .path("transaction_id");
    byReference(reference + "_shadow_" + provider);
    return id;
  }

  private String inflight(
      String source,
      String destination,
      long amount,
      @org.jspecify.annotations.Nullable String provider) {
    Map<String, Object> body = transfer("hold_" + UUID.randomUUID(), source, destination, amount);
    body.put("inflight", true);
    if (provider != null) {
      body.put("meta_data", Map.of("JBLINK_LINEAGE_PROVIDER", provider));
    }
    return as().body(body)
        .post("/transactions")
        .then()
        .statusCode(201)
        .extract()
        .path("transaction_id");
  }

  private String commit(String hold, @org.jspecify.annotations.Nullable Integer amount) {
    Map<String, Object> body = new HashMap<>();
    body.put("status", "commit");
    body.put("skip_queue", true);
    if (amount != null) {
      body.put("amount", amount);
    }
    return as().body(body)
        .put("/transactions/inflight/" + hold)
        .then()
        .statusCode(200)
        .extract()
        .path("transaction_id");
  }

  private void voidHold(String hold) {
    as().body(Map.of("status", "void", "skip_queue", true))
        .put("/transactions/inflight/" + hold)
        .then()
        .statusCode(200);
  }

  private String pay(String from, String to, long amount) {
    return as().body(transfer("pay_" + UUID.randomUUID(), from, to, amount))
        .post("/transactions")
        .then()
        .statusCode(201)
        .extract()
        .path("transaction_id");
  }

  private static Map<String, Object> transfer(
      String reference, String source, String destination, long amount) {
    Map<String, Object> body = new HashMap<>();
    body.put("amount", amount);
    body.put("precision", 100);
    body.put("currency", "USD");
    body.put("reference", reference);
    body.put("description", "lineage");
    body.put("source", source);
    body.put("destination", destination);
    body.put("allow_overdraft", "@world".equals(source));
    body.put("skip_queue", true);
    return body;
  }

  private JsonPath balanceLineage(String balanceId) {
    return as().get("/balances/" + balanceId + "/lineage")
        .then()
        .statusCode(200)
        .extract()
        .jsonPath();
  }

  private Map<String, Object> provider(Tracked t, String provider) {
    List<Map<String, Object>> providers = balanceLineage(t.balanceId()).getList("providers");
    return providers.stream()
        .filter(p -> provider.equals(p.get("provider")))
        .findFirst()
        .orElseThrow(() -> new AssertionError("no provider " + provider));
  }

  private void awaitBalance(String balanceId, String field, long expected) {
    await().atMost(WAIT).until(() -> field(balanceId, field) == expected);
  }

  private long field(String balanceId, String field) {
    return as().get("/balances/" + balanceId)
        .then()
        .statusCode(200)
        .extract()
        .jsonPath()
        .getLong(field);
  }

  private JsonPath byReference(String reference) {
    return await()
        .atMost(WAIT)
        .until(
            () -> as().get("/transactions/reference/" + reference).then().extract().response(),
            r -> r.statusCode() == 200)
        .jsonPath();
  }

  private String reference(String transactionId) {
    return as().get("/transactions/" + transactionId).then().extract().path("reference");
  }

  private String shadow(Tracked t, String provider) {
    return await()
        .atMost(WAIT)
        .until(
            () ->
                as().get(
                        "/balances/indicator/@"
                            + provider
                            + "_"
                            + t.identityId()
                            + "_lineage/currency/USD")
                    .then()
                    .extract()
                    .response(),
            r -> r.statusCode() == 200)
        .path("balance_id");
  }

  private String aggregate(Tracked t) {
    return as().get("/balances/indicator/@" + t.identityId() + "_lineage/currency/USD")
        .then()
        .statusCode(200)
        .extract()
        .path("balance_id");
  }

  private String apiKey(List<String> scopes) {
    return as().body(
            Map.of(
                "name", "lineage",
                "owner", "lineage-it",
                "scopes", scopes,
                "expires_at", "2099-01-01T00:00:00Z"))
        .post("/api-keys")
        .then()
        .statusCode(201)
        .extract()
        .path("key");
  }

  private OutboxEvent shadowEvent(String dedupKey) {
    List<String> rows =
        await()
            .atMost(WAIT)
            .until(
                () ->
                    query(
                        "SELECT id || '|' || payload::text FROM ledger.outbox_events"
                            + " WHERE tenant_id = ? AND event_type = 'LINEAGE' AND dedup_key = ?",
                        tenant,
                        dedupKey),
                r -> !r.isEmpty());
    String row = rows.getFirst();
    int bar = row.indexOf('|');
    @SuppressWarnings("unchecked")
    Map<String, Object> payload = JSON.readValue(row.substring(bar + 1), Map.class);
    return new OutboxEvent(
        Long.parseLong(row.substring(0, bar)),
        tenant,
        OutboxEventType.LINEAGE,
        "lineage",
        String.valueOf(payload.get("transaction_id")),
        dedupKey,
        payload,
        0,
        5,
        Instant.now());
  }

  private void redeliver(OutboxEvent event) {
    TenantContext.callAs(
        tenant,
        () -> {
          dispatcher.dispatch(event);
          return null;
        });
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> fixture(String name) {
    try (InputStream in =
        LineageInflightIT.class.getResourceAsStream("/fixtures/jblink/lineage/" + name)) {
      if (in == null) {
        throw new IllegalStateException("missing fixture " + name);
      }
      return JSON.readValue(in.readAllBytes(), Map.class);
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }

  private RequestSpecification as() {
    return with(master);
  }

  private RequestSpecification with(String key) {
    return given().port(port).header("X-Jblink-Key", key).contentType(ContentType.JSON);
  }

  private static void execute(String sql) {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps = c.prepareStatement(sql)) {
      ps.execute();
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  private static List<String> query(String sql, String... params) {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps = c.prepareStatement(sql)) {
      for (int i = 0; i < params.length; i++) {
        ps.setString(i + 1, params[i]);
      }
      try (ResultSet rs = ps.executeQuery()) {
        List<String> out = new ArrayList<>();
        while (rs.next()) {
          out.add(rs.getString(1));
        }
        return out;
      }
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }
}
