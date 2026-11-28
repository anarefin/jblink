package com.jblink.ledger;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.queue.consumer.PartitionWorker;
import com.jblink.ledger.queue.producer.LineageDispatcher;
import com.jblink.ledger.service.outbox.OutboxEvent;
import com.jblink.ledger.service.outbox.OutboxEventType;
import com.jblink.ledger.testsupport.LedgerContainers;
import io.restassured.http.ContentType;
import io.restassured.path.json.JsonPath;
import io.restassured.specification.RequestSpecification;
import java.math.BigInteger;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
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
 * Ticket 37 end to end (08 §6; 10 §4, §5 phase 9), api and worker in one process. Ports Jblink
 * {@code lineage_integration_test.go} ({@code TestLineageFullFlow}, {@code
 * TestLineageToLineageTransfer}, {@code TestLineageAllocationStrategies}) and the debit flows of
 * {@code lineage_test.go}, observed through the public API: the shadow balances
 * {@code @{provider}_{identity}_lineage}, the derived transactions by reference, and {@code
 * JBLINK_FUND_ALLOCATION} on the original. Amounts are minor units at precision 100.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "ledger.security.platform-admin-key=" + LineageIT.PLATFORM_KEY,
      "ledger.tenancy.master-key-bcrypt-cost=4",
      "ledger.outbox.poll-interval=200ms",
      "ledger.outbox.backoff-base=200ms",
      "ledger.queue.worker.enabled=true",
      "ledger.queue.worker.instance-id=lineage-it",
      "ledger.queue.worker.rebalance-interval=300ms"
    })
@Import(com.jblink.ledger.testsupport.LedgerContainersConfiguration.class)
@DirtiesContext
class LineageIT {

  static final String PLATFORM_KEY = "platform-it-key-lineage-0123456789";
  static final Duration WAIT = Duration.ofSeconds(30);
  static final JsonMapper JSON = JsonMapper.builder().build();

  @LocalServerPort int port;
  @Autowired LineageDispatcher dispatcher;
  @Autowired PartitionWorker worker;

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

  // TestLineageFullFlow: stripe 50 then paypal 30 into Alice (FIFO), she pays 70: stripe is spent
  // first, paypal keeps 10.
  @Test
  void fifoSpendsTheOldestProviderFirst() {
    Tracked alice = tracked("FIFO");
    deposit(alice, "stripe", 50);
    deposit(alice, "paypal", 30);

    String payment = pay(alice.balanceId(), merchant, 70);

    assertThat(allocation(payment)).containsExactly(entry("stripe", 5000), entry("paypal", 2000));
    assertThat(available(alice, "stripe")).isZero();
    assertThat(available(alice, "paypal")).isEqualTo(1000);
    assertThat(balance(alice.balanceId())).isEqualTo(1000);
    assertThat(balance(merchant)).isEqualTo(7000);
    JsonPath release = byReference(reference(payment) + "_release_stripe");
    assertThat(release.getString("source")).isEqualTo(aggregate(alice));
    assertThat(release.getString("destination")).isEqualTo(shadow(alice, "stripe"));
    assertThat(release.getString("meta_data._shadow_for")).isEqualTo(payment);
    assertThat(release.getString("meta_data._provider")).isEqualTo("stripe");
    assertThat(byReference(reference(payment) + "_release_paypal").getInt("precise_amount"))
        .isEqualTo(2000);
  }

  // A credit is mirrored: a shadow transaction from the provider's shadow to the aggregate, both in
  // the general ledger in the credit's currency and precision, and a LINEAGE event in the outbox.
  @Test
  void aCreditIsMirroredIntoTheProvidersShadowAndTheAggregate() {
    Tracked alice = tracked("FIFO");

    String credit = deposit(alice, "stripe", 50);

    JsonPath shadowTxn = byReference(reference(credit) + "_shadow_stripe");
    assertThat(shadowTxn.getString("source")).isEqualTo(shadow(alice, "stripe"));
    assertThat(shadowTxn.getString("destination")).isEqualTo(aggregate(alice));
    assertThat(shadowTxn.getInt("precise_amount")).isEqualTo(5000);
    assertThat(shadowTxn.getString("meta_data._shadow_for")).isEqualTo(credit);
    assertThat(shadowTxn.getString("meta_data._provider")).isEqualTo("stripe");
    JsonPath shadowBalance =
        as().get("/balances/indicator/@stripe_" + alice.identityId() + "_lineage/currency/USD")
            .then()
            .statusCode(200)
            .extract()
            .jsonPath();
    assertThat(shadowBalance.getString("ledger_id")).isEqualTo("general_ledger_id");
    assertThat(shadowBalance.getInt("precision")).isEqualTo(100);
    assertThat(available(alice, "stripe")).isEqualTo(5000);
    assertThat(balanceOf(aggregate(alice))).isEqualTo(5000);

    Map<String, Object> event = lineageEvent(credit).payload();
    assertThat(event)
        .containsEntry("transaction_id", credit)
        .containsEntry("lineage_type", "credit")
        .containsEntry("destination_balance_id", alice.balanceId())
        .containsEntry("provider", "stripe")
        .containsEntry("inflight", false)
        .containsKey("source_balance_id");
  }

  @Test
  void lifoSpendsTheNewestProviderFirst() {
    Tracked alice = tracked("LIFO");
    deposit(alice, "stripe", 50);
    deposit(alice, "paypal", 30);

    String payment = pay(alice.balanceId(), merchant, 70);

    assertThat(allocation(payment)).containsExactly(entry("paypal", 3000), entry("stripe", 4000));
    assertThat(available(alice, "paypal")).isZero();
    assertThat(available(alice, "stripe")).isEqualTo(1000);
  }

  // floor(7000 × 5000 / 8000) = 4375 from stripe, the remaining 2625 from paypal.
  @Test
  void proportionalSpendsProRata() {
    Tracked alice = tracked("PROPORTIONAL");
    deposit(alice, "stripe", 50);
    deposit(alice, "paypal", 30);

    String payment = pay(alice.balanceId(), merchant, 70);

    assertThat(allocation(payment)).containsExactly(entry("stripe", 4375), entry("paypal", 2625));
    assertThat(available(alice, "stripe")).isEqualTo(625);
    assertThat(available(alice, "paypal")).isEqualTo(375);
  }

  // 1.00 over three providers of 30.00 each: 33 + 33, and the remainder 34 lands on the last.
  @Test
  void proportionalRoundingRemainderLandsOnTheLastProvider() {
    Tracked alice = tracked("PROPORTIONAL");
    deposit(alice, "stripe", 30);
    deposit(alice, "paypal", 30);
    deposit(alice, "wise", 30);

    String payment = pay(alice.balanceId(), merchant, 1);

    assertThat(allocation(payment))
        .containsExactly(entry("stripe", 33), entry("paypal", 33), entry("wise", 34));
  }

  // TestLineageToLineageTransfer: the receiver inherits the providers the transfer was allocated.
  @Test
  void aTrackedDestinationReceivesTheAllocatedProviders() {
    Tracked sender = tracked("FIFO");
    Tracked receiver = tracked("FIFO");
    deposit(sender, "stripe", 100);
    deposit(sender, "bank", 50);

    String transfer = pay(sender.balanceId(), receiver.balanceId(), 80);

    assertThat(allocation(transfer)).containsExactly(entry("stripe", 8000));
    assertThat(available(sender, "stripe")).isEqualTo(2000);
    assertThat(available(sender, "bank")).isEqualTo(5000);
    JsonPath received = byReference(reference(transfer) + "_receive_stripe");
    assertThat(received.getString("source")).isEqualTo(shadow(receiver, "stripe"));
    assertThat(received.getString("destination")).isEqualTo(aggregate(receiver));
    assertThat(received.getInt("precise_amount")).isEqualTo(8000);
    assertThat(available(receiver, "stripe")).isEqualTo(8000);

    // The receiver's own spending then draws on what it inherited.
    String onward = pay(receiver.balanceId(), merchant, 30);
    assertThat(allocation(onward)).containsExactly(entry("stripe", 3000));
    assertThat(available(receiver, "stripe")).isEqualTo(5000);
  }

  // CG-3, D-13: delivering the same LINEAGE events again posts nothing more.
  @Test
  void aRedeliveredLineageEventPostsNothingTwice() {
    Tracked sender = tracked("FIFO");
    Tracked receiver = tracked("FIFO");
    String credit = deposit(sender, "stripe", 50);
    String transfer = pay(sender.balanceId(), receiver.balanceId(), 20);
    allocation(transfer);
    int derived = derivedCount();
    Map<String, BigInteger> balances = lineageBalances(sender, receiver);

    redeliver(lineageEvent(credit));
    redeliver(lineageEvent(transfer));
    redeliver(lineageEvent(transfer));

    assertThat(derivedCount()).isEqualTo(derived);
    assertThat(lineageBalances(sender, receiver)).isEqualTo(balances);
    assertThat(allocation(transfer)).containsExactly(entry("stripe", 2000));
  }

  // 08 §6: the worker's apply path writes the same LINEAGE events as the sync path.
  @Test
  void queuedTransactionsGetLineageWhenTheWorkerAppliesThem() {
    await().atMost(WAIT).until(() -> worker.heldPartitions().size() == 20);
    Tracked alice = tracked("FIFO");
    String creditRef = "q_dep_" + UUID.randomUUID();
    Map<String, Object> credit = transfer(creditRef, "@world", alice.balanceId(), 40);
    credit.put("skip_queue", false);
    credit.put("meta_data", Map.of("JBLINK_LINEAGE_PROVIDER", "stripe"));
    as().body(credit).post("/transactions").then().statusCode(201);
    String creditCopy = settled(creditRef + "_q").getString("transaction_id");
    byReference(creditRef + "_q_shadow_stripe");
    assertThat(available(alice, "stripe")).isEqualTo(4000);

    String payRef = "q_pay_" + UUID.randomUUID();
    Map<String, Object> payment = transfer(payRef, alice.balanceId(), merchant, 25);
    payment.put("skip_queue", false);
    as().body(payment).post("/transactions").then().statusCode(201);
    String paymentCopy = settled(payRef + "_q").getString("transaction_id");

    assertThat(allocation(paymentCopy)).containsExactly(entry("stripe", 2500));
    assertThat(available(alice, "stripe")).isEqualTo(1500);
    assertThat(lineageEvent(creditCopy).payload()).containsEntry("lineage_type", "credit");
  }

  // 03 §5: each split leg that touches a tracked balance gets its own lineage.
  @Test
  void eachSplitLegIntoATrackedBalanceGetsItsOwnLineage() {
    Tracked a = tracked("FIFO");
    Tracked b = tracked("FIFO");
    String reference = "split_" + UUID.randomUUID();
    Map<String, Object> body = transfer(reference, "@world", "", 100);
    body.remove("destination");
    body.put(
        "destinations",
        List.of(
            Map.of("identifier", a.balanceId(), "distribution", "60%"),
            Map.of("identifier", b.balanceId(), "distribution", "left")));
    body.put("meta_data", Map.of("JBLINK_LINEAGE_PROVIDER", "stripe"));
    as().body(body).post("/transactions").then().statusCode(201);

    assertThat(byReference(reference + "_1_shadow_stripe").getInt("precise_amount"))
        .isEqualTo(6000);
    assertThat(byReference(reference + "_2_shadow_stripe").getInt("precise_amount"))
        .isEqualTo(4000);
    assertThat(available(a, "stripe")).isEqualTo(6000);
    assertThat(available(b, "stripe")).isEqualTo(4000);
  }

  // A provider named on a tracked source's transfer is ignored: the allocation decides.
  @Test
  void aProviderTheTrackedSourceDoesNotHoldIsIgnored() {
    Tracked sender = tracked("FIFO");
    Tracked receiver = tracked("FIFO");
    deposit(sender, "stripe", 50);
    String reference = "fake_" + UUID.randomUUID();
    Map<String, Object> body = transfer(reference, sender.balanceId(), receiver.balanceId(), 10);
    body.put("meta_data", Map.of("JBLINK_LINEAGE_PROVIDER", "paypal"));
    String id =
        as().body(body)
            .post("/transactions")
            .then()
            .statusCode(201)
            .extract()
            .path("transaction_id");

    assertThat(allocation(id)).containsExactly(entry("stripe", 1000));
    assertThat(as().get("/transactions/reference/" + reference + "_shadow_paypal").statusCode())
        .isEqualTo(404);
    assertThat(available(receiver, "stripe")).isEqualTo(1000);
  }

  // A tracked source's provenance reaches a tracked destination only through the allocation: a
  // provider it does hold, named on the transfer, does not credit the destination a second time.
  @Test
  void aTrackedToTrackedTransferCreditsTheDestinationOnce() {
    Tracked sender = tracked("FIFO");
    Tracked receiver = tracked("FIFO");
    deposit(sender, "stripe", 50);
    String reference = "both_" + UUID.randomUUID();
    Map<String, Object> body = transfer(reference, sender.balanceId(), receiver.balanceId(), 20);
    body.put("meta_data", Map.of("JBLINK_LINEAGE_PROVIDER", "stripe"));
    String id =
        as().body(body)
            .post("/transactions")
            .then()
            .statusCode(201)
            .extract()
            .path("transaction_id");

    assertThat(allocation(id)).containsExactly(entry("stripe", 2000));
    assertThat(lineageEvent(id).payload()).containsEntry("lineage_type", "both");
    assertThat(available(receiver, "stripe")).isEqualTo(2000);
    assertThat(
            Long.parseLong(
                query(
                        "SELECT coalesce(sum(debit_balance), 0) FROM ledger.balances"
                            + " WHERE tenant_id = ? AND indicator LIKE ?",
                        tenant,
                        "@%\\_" + receiver.identityId() + "\\_lineage")
                    .getFirst()))
        .as("every shadow credit of the receiver")
        .isEqualTo(2000);
    assertThat(as().get("/transactions/reference/" + reference + "_shadow_stripe").statusCode())
        .isEqualTo(404);
  }

  // A client transaction that took a lineage step's reference first is never mistaken for that
  // step: the event fails loudly and no allocation is recorded.
  @Test
  void aClientTransactionUnderALineageReferenceFailsTheEventLoudly() {
    Tracked alice = tracked("FIFO");
    deposit(alice, "stripe", 50);
    String payRef = "pay_" + UUID.randomUUID();
    as().body(transfer(payRef + "_release_stripe", "@world", merchant, 1))
        .post("/transactions")
        .then()
        .statusCode(201);

    String payment =
        as().body(transfer(payRef, alice.balanceId(), merchant, 20))
            .post("/transactions")
            .then()
            .statusCode(201)
            .extract()
            .path("transaction_id");

    String failed =
        await()
            .atMost(WAIT)
            .until(
                () ->
                    query(
                        "SELECT status || '|' || coalesce(last_error, '') FROM ledger.outbox_events"
                            + " WHERE tenant_id = ? AND event_type = 'LINEAGE' AND dedup_key = ?",
                        tenant,
                        payment),
                r -> !r.isEmpty() && r.getFirst().startsWith("failed"))
            .getFirst();
    assertThat(failed).contains("not lineage of " + payment);
    assertThat(
            as().get("/transactions/" + payment)
                .then()
                .extract()
                .jsonPath()
                .getList("meta_data.JBLINK_FUND_ALLOCATION"))
        .isNull();
    assertThat(available(alice, "stripe")).isEqualTo(5000);
  }

  // Lineage metadata is server-owned: dropped from a client's create and metadata update.
  @Test
  void lineageMetadataIsServerOwned() {
    Map<String, Object> reserved = new HashMap<>();
    reserved.put("JBLINK_FUND_ALLOCATION", List.of(Map.of("provider", "stripe", "amount", 1)));
    reserved.put("_shadow_for", "txn_forged");
    reserved.put("_provider", "stripe");
    reserved.put("_lineage_type", "release");
    reserved.put("note", "kept");
    Map<String, Object> body = transfer("meta_" + UUID.randomUUID(), "@world", merchant, 1);
    body.put("meta_data", reserved);
    String id =
        as().body(body)
            .post("/transactions")
            .then()
            .statusCode(201)
            .extract()
            .path("transaction_id");

    JsonPath stored = as().get("/transactions/" + id).then().extract().jsonPath();
    assertThat(stored.getMap("meta_data"))
        .containsEntry("note", "kept")
        .doesNotContainKeys("JBLINK_FUND_ALLOCATION", "_shadow_for", "_provider", "_lineage_type");

    as().body(Map.of("meta_data", reserved)).post("/" + id + "/metadata").then().statusCode(200);
    assertThat(as().get("/transactions/" + id).then().extract().jsonPath().getMap("meta_data"))
        .doesNotContainKeys("JBLINK_FUND_ALLOCATION", "_shadow_for", "_provider", "_lineage_type");
  }

  // Provider names are short and plain, since they become references and indicators.
  @Test
  void aProviderNameOutsideTheAllowedCharsetIsRefused() {
    Map<String, Object> body = transfer("bad_" + UUID.randomUUID(), "@world", merchant, 1);
    body.put("meta_data", Map.of("JBLINK_LINEAGE_PROVIDER", "stripe/../x"));
    as().body(body).post("/transactions").then().statusCode(400);
    body.put("reference", "bad_" + UUID.randomUUID());
    body.put("meta_data", Map.of("JBLINK_LINEAGE_PROVIDER", "p".repeat(65)));
    as().body(body).post("/transactions").then().statusCode(400);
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

  /** A provider's deposit from {@code @world}; returns once its shadow transaction is posted. */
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

  /** The original's {@code JBLINK_FUND_ALLOCATION}, once recorded, as (provider, amount) pairs. */
  private List<Map.Entry<String, Long>> allocation(String transactionId) {
    List<Map<String, Object>> recorded =
        await()
            .atMost(WAIT)
            .until(
                () ->
                    as().get("/transactions/" + transactionId)
                        .then()
                        .statusCode(200)
                        .extract()
                        .jsonPath()
                        .<Map<String, Object>>getList("meta_data.JBLINK_FUND_ALLOCATION"),
                list -> list != null && !list.isEmpty());
    List<Map.Entry<String, Long>> result = new ArrayList<>();
    for (Map<String, Object> e : recorded) {
      result.add(entry((String) e.get("provider"), ((Number) e.get("amount")).longValue()));
    }
    return result;
  }

  private static Map.Entry<String, Long> entry(String provider, long amount) {
    return Map.entry(provider, amount);
  }

  private JsonPath byReference(String reference) {
    return await()
        .atMost(WAIT)
        .until(
            () -> as().get("/transactions/reference/" + reference).then().extract().response(),
            r -> r.statusCode() == 200)
        .jsonPath();
  }

  private JsonPath settled(String reference) {
    return byReference(reference);
  }

  private String reference(String transactionId) {
    return as().get("/transactions/" + transactionId).then().extract().path("reference");
  }

  private String shadow(Tracked t, String provider) {
    return as().get(
            "/balances/indicator/@" + provider + "_" + t.identityId() + "_lineage/currency/USD")
        .then()
        .statusCode(200)
        .extract()
        .path("balance_id");
  }

  private String aggregate(Tracked t) {
    return as().get("/balances/indicator/@" + t.identityId() + "_lineage/currency/USD")
        .then()
        .statusCode(200)
        .extract()
        .path("balance_id");
  }

  /** The provider's unspent funds in {@code t}'s lineage: shadow debit − credit, never negative. */
  private long available(Tracked t, String provider) {
    JsonPath shadow =
        as().get("/balances/" + shadow(t, provider)).then().statusCode(200).extract().jsonPath();
    long available = shadow.getLong("debit_balance") - shadow.getLong("credit_balance");
    assertThat(available).as("shadow %s of %s", provider, t.balanceId()).isNotNegative();
    return available;
  }

  private long balance(String balanceId) {
    return balanceOf(balanceId);
  }

  private long balanceOf(String balanceId) {
    return as().get("/balances/" + balanceId)
        .then()
        .statusCode(200)
        .extract()
        .jsonPath()
        .getLong("balance");
  }

  private Map<String, BigInteger> lineageBalances(Tracked... tracked) {
    Map<String, BigInteger> result = new LinkedHashMap<>();
    for (String sql :
        List.of(
            "SELECT balance_id || '=' || balance FROM ledger.balances WHERE tenant_id = ? AND indicator LIKE '%_lineage'")) {
      for (String row : query(sql, tenant)) {
        String[] parts = row.split("=");
        result.put(parts[0], new BigInteger(parts[1]));
      }
    }
    for (Tracked t : tracked) {
      result.put(t.balanceId(), BigInteger.valueOf(balanceOf(t.balanceId())));
    }
    return result;
  }

  private int derivedCount() {
    return Integer.parseInt(
        query(
                "SELECT count(*) FROM ledger.transactions WHERE tenant_id = ?"
                    + " AND meta_data->>'_shadow_for' IS NOT NULL",
                tenant)
            .getFirst());
  }

  private OutboxEvent lineageEvent(String transactionId) {
    List<String> rows =
        await()
            .atMost(WAIT)
            .until(
                () ->
                    query(
                        "SELECT id || '|' || payload::text FROM ledger.outbox_events"
                            + " WHERE tenant_id = ? AND event_type = 'LINEAGE' AND dedup_key = ?",
                        tenant,
                        transactionId),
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
        transactionId,
        transactionId,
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

  private RequestSpecification as() {
    return given().port(port).header("X-Jblink-Key", master).contentType(ContentType.JSON);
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
