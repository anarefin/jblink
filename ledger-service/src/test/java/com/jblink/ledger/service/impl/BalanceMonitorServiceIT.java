package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.ServiceTestApplication;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.BalanceMonitorService;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.InProcessBalanceMonitorCache;
import com.jblink.ledger.service.InflightService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.TransactionService;
import com.jblink.ledger.service.domain.BalanceSnapshot;
import com.jblink.ledger.service.model.BalanceMonitor;
import com.jblink.ledger.service.model.BalanceMonitorPatch;
import com.jblink.ledger.service.model.InflightAction;
import com.jblink.ledger.service.model.InflightActionRequest;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewBalanceMonitor;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.NewTenant;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Ticket 28 (05 §4, 08 §3, 03 §4 step 9): monitor CRUD, the {@code MONITOR_EVAL} rows every balance
 * write commits with, and evaluation, including the phase-4 edge-trigger CAS test (10 §6): edge
 * monitors fire exactly once per false→true transition however evaluations race or arrive out of
 * order. Ports Jblink {@code balance_monitor_trigger_test.go}, {@code
 * api/balance_monitor_{e2e,matrix,concurrency,defects_e2e}_test.go} and {@code
 * database/balance_monitor_state_test.go}.
 */
@SpringBootTest(
    classes = ServiceTestApplication.class,
    properties = {"spring.flyway.enabled=false", "ledger.tenancy.master-key-bcrypt-cost=4"})
@Import({LedgerContainersConfiguration.class, BalanceMonitorServiceIT.Meters.class})
class BalanceMonitorServiceIT {

  @TestConfiguration(proxyBeanMethods = false)
  static class Meters {
    @Bean
    MeterRegistry meterRegistry() {
      return new SimpleMeterRegistry();
    }
  }

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};

  @Autowired BalanceMonitorService monitors;
  @Autowired TransactionService transactions;
  @Autowired InflightService inflight;
  @Autowired BalanceService balances;
  @Autowired LedgerService ledgers;
  @Autowired TenantService tenants;
  @Autowired InProcessBalanceMonitorCache cache;

  String tenant;
  String ledger;
  String watched;
  String other;

  @BeforeEach
  void tenant() {
    tenant = tenants.create(NewTenant.named("monitors", null)).tenant().tenantId();
    ledger = as(() -> ledgers.create(new NewLedger("ops", Map.of()))).ledgerId();
    watched = balance();
    other = balance();
  }

  // --- CRUD (05 §4) ---

  @Test
  void aMonitorIsStoredWithAMonIdAPreciseValueAndTheEdgeDefault() {
    BalanceMonitor m =
        as(() ->
            monitors.create(
                new NewBalanceMonitor(
                    watched,
                    "balance",
                    "<",
                    new BigDecimal("1000.00"),
                    100,
                    "https://cb",
                    "low",
                    null)));

    assertThat(m.monitorId()).startsWith("mon_");
    assertThat(m.condition().preciseValue()).isEqualTo(BigInteger.valueOf(100_000));
    assertThat(m.trigger()).isEqualTo("edge");
    assertThat(m.conditionState()).isFalse();
    assertThat(m.description()).isEqualTo("low");
    assertThat(as(() -> monitors.get(m.monitorId()))).isEqualTo(m);
  }

  // TestCreateMonitor_FractionalThreshold_RealDB: 0.29 x 100 is 29, not 28.
  @Test
  void aFractionalThresholdIsRoundedHalfUpNotTruncated() {
    assertThat(create("balance", ">", "0.29", 100, "edge").condition().preciseValue())
        .isEqualTo(BigInteger.valueOf(29));
    assertThat(create("balance", ">", "1.005", 100, "level").condition().preciseValue())
        .isEqualTo(BigInteger.valueOf(101));
  }

  @Test
  void aLevelMonitorReportsNoConditionState() {
    assertThat(create("balance", ">", "1", 100, "level").conditionState()).isNull();
  }

  @Test
  void aMonitorOnABalanceTheTenantDoesNotHaveIs404BalNotFound() {
    String foreignTenant = tenants.create(NewTenant.named("foreign", null)).tenant().tenantId();
    String foreignLedger =
        TenantContext.callAs(foreignTenant, () -> ledgers.create(new NewLedger("x", Map.of())))
            .ledgerId();
    String foreign =
        TenantContext.callAs(
                foreignTenant,
                () ->
                    balances.create(
                        new NewBalance(
                            foreignLedger, "USD", null, 100L, null, false, "FIFO", Map.of())))
            .balanceId();

    for (String balance : List.of("bln_missing", foreign)) {
      assertThatThrownBy(() ->
              as(() ->
                  monitors.create(
                      new NewBalanceMonitor(
                          balance, "balance", ">", BigDecimal.ONE, 1, null, null, null))))
          .satisfies(
              e -> assertThat(((LedgerException) e).code()).isEqualTo(ErrorCode.BAL_NOT_FOUND));
    }
  }

  @Test
  void anUnknownTriggerFieldOrOperatorIsAValidationError() {
    for (NewBalanceMonitor bad :
        List.of(
            new NewBalanceMonitor(watched, "balance", ">", BigDecimal.ONE, 1, null, null, "often"),
            new NewBalanceMonitor(watched, "amount", ">", BigDecimal.ONE, 1, null, null, null),
            new NewBalanceMonitor(watched, "balance", "==", BigDecimal.ONE, 1, null, null, null))) {
      assertThatThrownBy(() -> as(() -> monitors.create(bad)))
          .satisfies(e ->
              assertThat(((LedgerException) e).code()).isEqualTo(ErrorCode.GEN_VALIDATION_ERROR));
    }
  }

  @Test
  void anUnknownMonitorIs404BalMonitorNotFound() {
    for (Runnable call :
        List.<Runnable>of(
            () -> as(() -> monitors.get("mon_missing")),
            () -> as(() -> monitors.update("mon_missing", patch().description("x").build())),
            () ->
                as(() -> {
                  monitors.delete("mon_missing");
                  return null;
                }))) {
      assertThatThrownBy(call::run)
          .satisfies(e ->
              assertThat(((LedgerException) e).code()).isEqualTo(ErrorCode.BAL_MONITOR_NOT_FOUND));
    }
  }

  @Test
  void monitorsAreListedForTheTenantAndPerBalance() {
    BalanceMonitor a = create("balance", ">", "1", 100, "edge");
    BalanceMonitor b = create("balance", "<", "1", 100, "level");
    BalanceMonitor c = createOn(other, "debit_balance", ">", "5", 100, "edge");

    assertThat(as(() -> monitors.list()))
        .extracting(BalanceMonitor::monitorId)
        .containsExactly(a.monitorId(), b.monitorId(), c.monitorId());
    assertThat(as(() -> monitors.listByBalance(watched)))
        .extracting(BalanceMonitor::monitorId)
        .containsExactly(a.monitorId(), b.monitorId());
    assertThat(as(() -> monitors.listByBalance("bln_missing"))).isEmpty();
  }

  @Test
  void aDeletedMonitorIsGone() {
    BalanceMonitor m = create("balance", ">", "1", 100, "edge");
    as(() -> {
      monitors.delete(m.monitorId());
      return null;
    });
    assertThatThrownBy(() -> as(() -> monitors.get(m.monitorId())))
        .isInstanceOf(LedgerException.class);
  }

  // --- PUT, a partial update (Jblink TestBalanceMonitor_*OnPut*, TestUpdateMonitor_*) ---

  @Test
  void anOmittedDescriptionIsKeptAndAnEmptyOneClearsIt() {
    BalanceMonitor m =
        as(() ->
            monitors.create(
                new NewBalanceMonitor(
                    watched, "balance", ">", BigDecimal.ONE, 100, null, "named", null)));

    update(m, patch().operator("<").build());
    assertThat(get(m).description()).isEqualTo("named");
    assertThat(get(m).condition().operator()).isEqualTo("<");

    update(m, patch().description("").build());
    assertThat(get(m).description()).isEmpty();
  }

  @Test
  void omittedFieldsKeepTheStoredOnes() {
    BalanceMonitor m = create("credit_balance", ">=", "12.5", 100, "level");

    update(m, patch().description("renamed").build());

    BalanceMonitor after = get(m);
    assertThat(after.balanceId()).isEqualTo(watched);
    assertThat(after.condition()).isEqualTo(m.condition());
    assertThat(after.trigger()).isEqualTo("level");
  }

  @Test
  void aPrecisionWithoutAValueKeepsTheStoredLineAndSaysSo() {
    BalanceMonitor m = create("balance", ">", "10", 100, "edge");

    boolean unchanged = as(() -> monitors.update(m.monitorId(), patch().precision(1000L).build()));

    assertThat(unchanged).isTrue();
    assertThat(get(m).condition().precision()).isEqualTo(100);
    assertThat(get(m).condition().preciseValue()).isEqualTo(BigInteger.valueOf(1000));
  }

  @Test
  void aValueAndPrecisionRescaleTheLine() {
    BalanceMonitor m = create("balance", ">", "10", 100, "edge");

    boolean unchanged =
        as(() -> monitors.update(m.monitorId(), patch().value("2.5").precision(1000L).build()));

    assertThat(unchanged).isFalse();
    assertThat(get(m).condition().preciseValue()).isEqualTo(BigInteger.valueOf(2500));
  }

  // TestUpdateMonitor_JSONValueZeroWithoutFieldMovesTheLine / _SDKRenameJSONKeepsTheStoredLine.
  @Test
  void anExplicitZeroMovesTheLineButTheSdkRenameShapeDoesNot() {
    BalanceMonitor m = create("balance", ">", "10", 100, "edge");

    update(m, patch().value("0").fieldSent("").operatorSent("").description("sdk").build());
    assertThat(get(m).condition().preciseValue()).isEqualTo(BigInteger.valueOf(1000));

    update(m, patch().value("0").build());
    assertThat(get(m).condition().preciseValue()).isZero();
  }

  @Test
  void anUpdateWithAnUnknownOperatorOrTriggerIsAValidationError() {
    BalanceMonitor m = create("balance", ">", "10", 100, "edge");
    for (BalanceMonitorPatch bad :
        List.of(patch().operator("~").build(), patch().trigger("sometimes").build())) {
      assertThatThrownBy(() -> update(m, bad))
          .satisfies(e ->
              assertThat(((LedgerException) e).code()).isEqualTo(ErrorCode.GEN_VALIDATION_ERROR));
    }
  }

  @Test
  void movingAMonitorToABalanceTheTenantDoesNotHaveIs404() {
    BalanceMonitor m = create("balance", ">", "10", 100, "edge");
    assertThatThrownBy(() -> update(m, patch().balanceId("bln_missing").build()))
        .satisfies(
            e -> assertThat(((LedgerException) e).code()).isEqualTo(ErrorCode.BAL_NOT_FOUND));
  }

  // --- Cache (08 §3, Jblink TestUpdateMonitor_InvalidatesBothBalancesWhenMoved) ---

  @Test
  void theCacheIsEvictedOnCreateUpdateAndDeleteForEveryBalanceConcerned() {
    BalanceMonitor m = create("balance", ">", "10", 100, "level");
    evaluate(snapshot(watched, 2, 0));
    evaluate(snapshot(other, 2, 0));
    assertThat(cache.isCached(tenant, watched)).isTrue();
    assertThat(cache.isCached(tenant, other)).isTrue();

    update(m, patch().balanceId(other).build());
    assertThat(cache.isCached(tenant, watched)).isFalse();
    assertThat(cache.isCached(tenant, other)).isFalse();

    evaluate(snapshot(other, 3, 0));
    create("balance", ">", "1", 100, "edge");
    assertThat(cache.isCached(tenant, watched)).isFalse();

    evaluate(snapshot(other, 4, 0));
    as(() -> {
      monitors.delete(m.monitorId());
      return null;
    });
    assertThat(cache.isCached(tenant, other)).isFalse();
  }

  // TestBalanceMonitor_MovedMonitorFollowsItsBalance / _MovedLevelMonitorStopsAlerting...
  @Test
  void aMovedMonitorFollowsItsNewBalance() {
    BalanceMonitor m = create("balance", ">=", "0", 100, "level");
    update(m, patch().balanceId(other).build());

    assertThat(evaluate(snapshot(watched, 2, 5))).isZero();
    assertThat(evaluate(snapshot(other, 2, 5))).isEqualTo(1);
  }

  // --- Level (08 §3; TestCheckBalanceMonitors_LevelFiresEveryTime) ---

  @Test
  void aLevelMonitorFiresOnEveryEvaluationWhileTheConditionHolds() {
    BalanceMonitor m = create("balance", "<", "10", 100, "level");

    assertThat(evaluate(snapshot(watched, 2, 500))).isEqualTo(1);
    assertThat(evaluate(snapshot(watched, 3, 600))).isEqualTo(1);
    assertThat(evaluate(snapshot(watched, 4, 1000))).isZero();
    assertThat(evaluate(snapshot(watched, 5, 999))).isEqualTo(1);

    assertThat(alerts(m)).hasSize(3);
  }

  // --- Edge (08 §3; the phase-4 exit CAS test) ---

  @Test
  void anEdgeMonitorFiresOnceOnCrossingAndAgainOnlyAfterReArming() {
    BalanceMonitor m = create("balance", "<", "10", 100, "edge");

    List<Integer> fired = new ArrayList<>();
    long[] balancesWalk = {2000, 500, 400, 300, 2000, 1500, 100, 50};
    for (int i = 0; i < balancesWalk.length; i++) {
      fired.add(evaluate(snapshot(watched, i + 2, balancesWalk[i])));
    }

    // false, true(fire), true, true, false, false, true(fire), true
    assertThat(fired).containsExactly(0, 1, 0, 0, 0, 0, 1, 0);
    assertThat(alerts(m)).hasSize(2);
  }

  // TestCheckBalanceMonitors_EdgeStaleEvaluationDoesNotFire: an older version after a newer one.
  @Test
  void anOlderBalanceVersionArrivingAfterANewerOneNeverFires() {
    BalanceMonitor m = create("balance", "<", "10", 100, "edge");

    assertThat(evaluate(snapshot(watched, 5, 500))).isEqualTo(1); // crossed at v5
    assertThat(evaluate(snapshot(watched, 6, 2000))).isZero(); // recovered at v6
    assertThat(evaluate(snapshot(watched, 4, 100))).isZero(); // stale v4 holds: ignored
    assertThat(evaluate(snapshot(watched, 5, 500))).isZero(); // v5 redelivered: ignored
    assertThat(evaluate(snapshot(watched, 7, 300))).isEqualTo(1); // the next real crossing

    assertThat(alerts(m)).hasSize(2);
  }

  @Test
  void aStaleFalseEvaluationDoesNotReArmTheMonitor() {
    BalanceMonitor m = create("balance", "<", "10", 100, "edge");

    assertThat(evaluate(snapshot(watched, 5, 500))).isEqualTo(1);
    assertThat(evaluate(snapshot(watched, 3, 5000))).isZero(); // stale recovery: ignored
    assertThat(evaluate(snapshot(watched, 6, 400))).isZero(); // still below: no second alert

    assertThat(alerts(m)).hasSize(1);
  }

  // TestTransitionMonitorState_ConcurrentEvaluations_RealDB / TestBalanceMonitorEdge_Concurrent...
  @Test
  void concurrentEvaluationsOfTheSameCrossingFireExactlyOnce() throws Exception {
    BalanceMonitor m = create("balance", "<", "10", 100, "edge");

    int threads = 16;
    List<Integer> fired = race(threads, i -> snapshot(watched, 9, 500));

    assertThat(fired.stream().mapToInt(Integer::intValue).sum()).isEqualTo(1);
    assertThat(alerts(m)).hasSize(1);
  }

  // Concurrent evaluations of many versions, shuffled, all below the line: one crossing.
  @Test
  void concurrentOutOfOrderEvaluationsOfOneTransitionFireExactlyOnce() throws Exception {
    BalanceMonitor m = create("balance", "<", "10", 100, "edge");
    List<Integer> versions = new ArrayList<>(IntStream.rangeClosed(2, 41).boxed().toList());
    Collections.shuffle(versions);

    List<Integer> fired = race(versions.size(), i -> snapshot(watched, versions.get(i), 500));

    assertThat(fired.stream().mapToInt(Integer::intValue).sum()).isEqualTo(1);
    assertThat(alerts(m)).hasSize(1);
  }

  // TestBalanceMonitorEdge_MixedTriggersOnOneBalance / _DuplicateMonitors / _ManyMonitors...
  @Test
  void eachMonitorOfABalanceKeepsItsOwnState() {
    BalanceMonitor edgeA = create("balance", "<", "10", 100, "edge");
    BalanceMonitor edgeB = create("balance", "<", "10", 100, "edge");
    BalanceMonitor level = create("balance", "<", "10", 100, "level");
    BalanceMonitor never = create("debit_balance", ">", "1000000", 100, "edge");

    evaluate(snapshot(watched, 2, 500));
    evaluate(snapshot(watched, 3, 400));

    assertThat(alerts(edgeA)).hasSize(1);
    assertThat(alerts(edgeB)).hasSize(1);
    assertThat(alerts(level)).hasSize(2);
    assertThat(alerts(never)).isEmpty();
  }

  // TestBalanceMonitorEdge_CreatedWhileConditionAlreadyHolds: the first evaluation is a crossing.
  @Test
  void anEdgeMonitorCreatedWhileItsConditionHoldsFiresOnTheFirstWrite() {
    BalanceMonitor m = create("balance", "<", "10", 100, "edge");
    assertThat(evaluate(snapshot(watched, 2, -500))).isEqualTo(1);
    assertThat(alerts(m)).hasSize(1);
  }

  // TestBalanceMonitorEdge_DeleteWhileTriggered.
  @Test
  void aDeletedMonitorNeverFires() {
    BalanceMonitor m = create("balance", "<", "10", 100, "level");
    as(() -> {
      monitors.delete(m.monitorId());
      return null;
    });
    assertThat(evaluate(snapshot(watched, 2, 0))).isZero();
  }

  // 08 §3: the payload is the monitor (no call_back_url) plus the balance snapshot.
  @Test
  void theAlertCarriesTheMonitorAndTheBalanceSnapshotButNoCallbackUrl() {
    BalanceMonitor m =
        as(() ->
            monitors.create(
                new NewBalanceMonitor(
                    watched,
                    "balance",
                    "<",
                    new BigDecimal("10.00"),
                    100,
                    "https://secret.example/cb",
                    "low",
                    null)));
    evaluate(snapshot(watched, 3, 500));

    Map<String, Object> payload = alerts(m).getFirst();
    assertThat(payload).containsEntry("event", "balance.monitor");
    assertThat(payload.toString()).doesNotContain("secret.example").doesNotContain("call_back");
    @SuppressWarnings("unchecked")
    Map<String, Object> data = (Map<String, Object>) payload.get("data");
    assertThat(data)
        .containsEntry("monitor_id", m.monitorId())
        .containsEntry("balance_id", watched)
        .containsEntry("description", "low")
        .containsEntry("trigger", "edge")
        .containsEntry("condition_state", true);
    assertThat(data.get("condition").toString())
        .contains("field=balance", "operator=<", "precise_value=1000", "value=10");
    @SuppressWarnings("unchecked")
    Map<String, Object> balance = (Map<String, Object>) data.get("balance");
    assertThat(balance).containsEntry("balance_id", watched).containsEntry("version", 3);
    assertThat(balance.get("balance").toString()).isEqualTo("500");
  }

  // --- The commit points write MONITOR_EVAL rows (03 §4 step 9) ---

  @Test
  void aSyncTransferWritesOneMonitorEvaluationPerBalanceAsOfThatWrite() {
    Transaction t =
        as(() ->
            transactions.record(
                TransactionServiceIT.txn("12.34", watched, other).allowOverdraft().build()));

    BalanceSnapshot src = evaluation(watched, 2);
    BalanceSnapshot dst = evaluation(other, 2);
    assertThat(src.debitBalance()).isEqualTo(BigInteger.valueOf(1234));
    assertThat(src.balance()).isEqualTo(BigInteger.valueOf(-1234));
    assertThat(dst.creditBalance()).isEqualTo(BigInteger.valueOf(1234));
    assertThat(monitorEvalTransaction(watched, 2)).isEqualTo(t.transactionId());
  }

  // TestBalanceMonitorEdge_InflightCommit: hold, then commit, each write evaluated as of itself.
  @Test
  void anInflightHoldAndItsCommitEachWriteTheirOwnEvaluations() {
    Transaction hold =
        as(() ->
            transactions.record(
                TransactionServiceIT.txn("5", watched, other).allowOverdraft().inflight().build()));
    as(() ->
        inflight.act(
            new InflightActionRequest(
                hold.transactionId(), InflightAction.COMMIT, null, null, null, true)));

    BalanceSnapshot held = evaluation(watched, 2);
    BalanceSnapshot committed = evaluation(watched, 3);
    assertThat(held.inflightDebitBalance()).isEqualTo(BigInteger.valueOf(500));
    assertThat(held.debitBalance()).isZero();
    assertThat(committed.inflightDebitBalance()).isZero();
    assertThat(committed.debitBalance()).isEqualTo(BigInteger.valueOf(500));
    // Item 12: the hold's and the commit's evaluations share one ordering key per balance (so the
    // relay delivers them in write order and the CAS never sees v3 before v2), and that key is not
    // the balance's ENQUEUE key ("balance"), so a parked evaluation never holds back its tasks.
    assertThat(
            rows(
                "SELECT DISTINCT aggregate_type FROM ledger.outbox_events WHERE tenant_id = ?"
                    + " AND event_type = 'MONITOR_EVAL' AND aggregate_id = ?",
                watched))
        .containsExactly("balance_monitor");
  }

  // The whole path: a monitor, two transfers, the evaluations they wrote.
  @Test
  void transfersAcrossTheLineFireAnEdgeMonitorOnce() {
    BalanceMonitor m = create("balance", "<", "-10", 100, "edge");
    for (int i = 0; i < 3; i++) {
      as(() ->
          transactions.record(
              TransactionServiceIT.txn("6", watched, other).allowOverdraft().build()));
    }
    for (long v = 2; v <= 4; v++) {
      evaluate(evaluation(watched, v));
    }
    // -6 (no), -12 (cross), -18 (still below)
    assertThat(alerts(m)).hasSize(1);
  }

  // --- helpers ---

  private BalanceMonitor create(
      String field, String operator, String value, long precision, String trigger) {
    return createOn(watched, field, operator, value, precision, trigger);
  }

  private BalanceMonitor createOn(
      String balance, String field, String operator, String value, long precision, String trigger) {
    return as(() ->
        monitors.create(
            new NewBalanceMonitor(
                balance, field, operator, new BigDecimal(value), precision, null, null, trigger)));
  }

  private BalanceMonitor get(BalanceMonitor m) {
    return as(() -> monitors.get(m.monitorId()));
  }

  private void update(BalanceMonitor m, BalanceMonitorPatch patch) {
    as(() -> monitors.update(m.monitorId(), patch));
  }

  private int evaluate(BalanceSnapshot s) {
    return as(() -> monitors.evaluate(s));
  }

  private List<Integer> race(int n, java.util.function.IntFunction<BalanceSnapshot> snapshot)
      throws Exception {
    CountDownLatch start = new CountDownLatch(1);
    try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
      List<Future<Integer>> results = new ArrayList<>();
      for (int i = 0; i < n; i++) {
        int index = i;
        results.add(
            pool.submit(() -> {
              start.await();
              return evaluate(snapshot.apply(index));
            }));
      }
      start.countDown();
      List<Integer> fired = new ArrayList<>();
      for (Future<Integer> f : results) {
        fired.add(f.get());
      }
      return fired;
    }
  }

  private static BalanceSnapshot snapshot(String balance, long version, long amount) {
    BigInteger b = BigInteger.valueOf(amount);
    BigInteger credit = b.signum() >= 0 ? b : BigInteger.ZERO;
    BigInteger debit = b.signum() >= 0 ? BigInteger.ZERO : b.negate();
    return new BalanceSnapshot(
        balance, version, b, credit, debit, BigInteger.ZERO, BigInteger.ZERO, BigInteger.ZERO);
  }

  private String balance() {
    return as(() ->
            balances.create(
                new NewBalance(ledger, "USD", null, 100L, null, false, "FIFO", Map.of())))
        .balanceId();
  }

  private List<Map<String, Object>> alerts(BalanceMonitor m) {
    return rows(
            "SELECT payload::text FROM ledger.outbox_events WHERE tenant_id = ?"
                + " AND event_type = 'WEBHOOK' AND payload->>'event' = 'balance.monitor'"
                + " AND aggregate_id = ? ORDER BY id",
            m.monitorId())
        .stream()
        .map(p -> JSON.readValue(p, MAP))
        .toList();
  }

  private BalanceSnapshot evaluation(String balance, long version) {
    List<String> rows =
        rows(
            "SELECT payload::text FROM ledger.outbox_events WHERE tenant_id = ?"
                + " AND event_type = 'MONITOR_EVAL' AND aggregate_id = ?"
                + " AND (payload->>'version')::bigint = "
                + version,
            balance);
    assertThat(rows).as("MONITOR_EVAL of %s v%d", balance, version).hasSize(1);
    return BalanceSnapshot.fromMap(JSON.readValue(rows.getFirst(), MAP));
  }

  private @Nullable String monitorEvalTransaction(String balance, long version) {
    List<String> rows =
        rows(
            "SELECT payload->>'transaction_id' FROM ledger.outbox_events WHERE tenant_id = ?"
                + " AND event_type = 'MONITOR_EVAL' AND aggregate_id = ?"
                + " AND (payload->>'version')::bigint = "
                + version,
            balance);
    return rows.isEmpty() ? null : rows.getFirst();
  }

  private List<String> rows(String sql, String arg) {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps = c.prepareStatement(sql)) {
      ps.setString(1, tenant);
      ps.setString(2, arg);
      List<String> rows = new ArrayList<>();
      try (ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
          rows.add(rs.getString(1));
        }
      }
      return rows;
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  private <T> T as(Supplier<T> work) {
    return TenantContext.callAs(tenant, work::get);
  }

  private static PatchBuilder patch() {
    return new PatchBuilder();
  }

  /** A {@link BalanceMonitorPatch} as a JSON body would produce it. */
  static final class PatchBuilder {
    private @Nullable String balanceId;
    private @Nullable String field;
    private boolean fieldSent;
    private @Nullable String operator;
    private boolean operatorSent;
    private @Nullable BigDecimal value;
    private boolean valueSent;
    private @Nullable Long precision;
    private @Nullable String description;
    private boolean descriptionSent;
    private @Nullable String trigger;

    PatchBuilder balanceId(String v) {
      balanceId = v;
      return this;
    }

    PatchBuilder field(String v) {
      field = v;
      fieldSent = true;
      return this;
    }

    PatchBuilder fieldSent(String v) {
      return field(v);
    }

    PatchBuilder operator(String v) {
      operator = v;
      operatorSent = true;
      return this;
    }

    PatchBuilder operatorSent(String v) {
      return operator(v);
    }

    PatchBuilder value(String v) {
      value = new BigDecimal(v);
      valueSent = true;
      return this;
    }

    PatchBuilder precision(Long v) {
      precision = v;
      return this;
    }

    PatchBuilder description(String v) {
      description = v;
      descriptionSent = true;
      return this;
    }

    PatchBuilder trigger(String v) {
      trigger = v;
      return this;
    }

    BalanceMonitorPatch build() {
      return new BalanceMonitorPatch(
          balanceId,
          field,
          fieldSent,
          operator,
          operatorSent,
          value,
          valueSent,
          precision,
          description,
          descriptionSent,
          trigger);
    }
  }
}
