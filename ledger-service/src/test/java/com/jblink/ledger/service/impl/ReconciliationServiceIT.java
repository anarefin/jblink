package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.ServiceTestApplication;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.MatchingRuleService;
import com.jblink.ledger.service.ReconciliationRunService;
import com.jblink.ledger.service.ReconciliationService;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.TransactionQueryService;
import com.jblink.ledger.service.TransactionService;
import com.jblink.ledger.service.model.InstantExternalRecord;
import com.jblink.ledger.service.model.MatchingCriterion;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.NewMatchingRule;
import com.jblink.ledger.service.model.NewTenant;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.service.model.Reconciliation;
import com.jblink.ledger.service.model.StartReconciliation;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

/**
 * Ticket 36 at the service seam against PostgreSQL (08 §5.3-5.4): start validation, the three
 * strategies, dry run, the worker's open-run poll and a failing plan. The HTTP and worker paths are
 * covered by {@code ReconciliationRunIT} and {@code ReconciliationWorkerIT} in ledger-app.
 */
@SpringBootTest(
    classes = ServiceTestApplication.class,
    properties = {
      "spring.flyway.enabled=false",
      "ledger.tenancy.master-key-bcrypt-cost=4",
      "ledger.reconciliation.progress-interval=2",
      "ledger.reconciliation.max-instant-transactions=5"
    })
@Import(LedgerContainersConfiguration.class)
class ReconciliationServiceIT {

  @Autowired ReconciliationService reconciliations;
  @Autowired ReconciliationRunService runs;
  @Autowired MatchingRuleService rules;
  @Autowired LedgerService ledgers;
  @Autowired BalanceService balances;
  @Autowired TransactionService transactions;
  @Autowired TransactionQueryService queries;
  @Autowired TenantService tenants;

  String tenant;
  String ledger;
  String src;
  String dst;
  final Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);

  @BeforeEach
  void tenant() {
    tenant = tenants.create(NewTenant.named("recon", null)).tenant().tenantId();
    ledger = as(() -> ledgers.create(new NewLedger("ops", Map.of()))).ledgerId();
    src = balance();
    dst = balance();
  }

  @Test
  void startValidatesStrategyGroupingAndRules() {
    String rule = rule(c("amount", "equals", "0"));
    assertCode(
        () -> start("u", "one_to_one", List.of(), null), ErrorCode.RECON_MATCHING_RULES_REQUIRED);
    assertCode(() -> start("u", "fuzzy", List.of(rule), null), ErrorCode.GEN_VALIDATION_ERROR);
    assertCode(() -> start("u", null, List.of(rule), null), ErrorCode.GEN_VALIDATION_ERROR);
    assertCode(
        () -> start("u", "one_to_many", List.of(rule), null), ErrorCode.GEN_VALIDATION_ERROR);
    assertCode(
        () -> start("u", "one_to_many", List.of(rule), "meta_data.a b"),
        ErrorCode.GEN_VALIDATION_ERROR);
    assertCode(
        () -> start("u", "many_to_one", List.of(rule), "meta_data.x"),
        ErrorCode.GEN_VALIDATION_ERROR);
    assertCode(
        () -> start("u", "one_to_one", List.of("rule_missing"), null),
        ErrorCode.RECON_RULE_NOT_FOUND);
    assertCode(() -> as(() -> reconciliations.get("recon_missing")), ErrorCode.RECON_NOT_FOUND);

    String id = start("upload_none", "one_to_one", List.of(rule), " ");
    Reconciliation r = as(() -> reconciliations.get(id));
    assertThat(r.status()).isEqualTo("started");
    assertThat(r.uploadId()).isEqualTo("upload_none");
    assertThat(runs.openRuns(1000)).contains(new ReconciliationRunService.OpenRun(tenant, id));
    drive(id);
    assertThat(as(() -> reconciliations.get(id)).status()).isEqualTo("completed");
    assertThat(as(() -> runs.begin(id))).isFalse();
    assertThat(as(() -> runs.processNext(id))).isFalse();
  }

  @Test
  void startInstantValidatesItsList() {
    String rule = rule(c("amount", "equals", "0"));
    assertCode(
        () -> instant(List.of(), "one_to_one", List.of(rule), null, false),
        ErrorCode.RECON_EXTERNAL_TXNS_REQUIRED);
    List<InstantExternalRecord> six = new ArrayList<>();
    for (int i = 0; i < 6; i++) {
      six.add(ext(null, "1", "r"));
    }
    assertCode(
        () -> instant(six, null, List.of(rule), null, false), ErrorCode.GEN_VALIDATION_ERROR);
    assertCode(
        () ->
            instant(
                List.of(ext("a", "1", "r"), ext("a", "2", "r")), null, List.of(rule), null, false),
        ErrorCode.GEN_VALIDATION_ERROR);
  }

  @Test
  void oneToOneMatchesOnceAndStampsUnlessDryRun() {
    String a = internal("100", Map.of());
    String rule = rule(c("amount", "equals", "0.01"), c("currency", "equals", null));
    String id =
        instant(
            List.of(ext("e1", "101", "x"), ext("e2", "100", "y"), ext("e3", "7", "z")),
            null,
            List.of(rule),
            null,
            false);
    drive(id);
    Reconciliation r = as(() -> reconciliations.get(id));
    assertThat(r.matchedTransactions()).isEqualTo(1);
    assertThat(r.unmatchedTransactions()).isEqualTo(2);
    assertThat(r.completedAt()).isNotNull();
    assertThat(as(() -> queries.get(a)).metaData())
        .containsEntry("reconciled", true)
        .containsEntry("external_txn_id", "e1")
        .containsEntry("reconciliation_id", id);

    String b = internal("55", Map.of());
    String dry = instant(List.of(ext("d", "55", "x")), null, List.of(rule), null, true);
    drive(dry);
    assertThat(as(() -> reconciliations.get(dry)).matchedTransactions()).isEqualTo(1);
    assertThat(as(() -> queries.get(b)).metaData()).doesNotContainKey("reconciled");
  }

  @Test
  void oneToManyAndManyToOneMatchGroups() {
    String p1 = internal("40", Map.of("batch", "B"));
    String p2 = internal("60", Map.of("batch", "B"));
    String rule = rule(c("amount", "equals", "0"));
    String grouped =
        instant(
            List.of(ext("e1", "100", "r"), ext("e2", "1", "r")),
            "one_to_many",
            List.of(rule),
            "meta_data.batch",
            false);
    drive(grouped);
    Reconciliation g = as(() -> reconciliations.get(grouped));
    assertThat(g.matchedTransactions()).isEqualTo(2);
    assertThat(g.unmatchedTransactions()).isEqualTo(1);
    assertThat(as(() -> queries.get(p1)).metaData()).containsEntry("external_txn_id", "e1");
    assertThat(as(() -> queries.get(p2)).metaData()).containsEntry("external_txn_id", "e1");

    String target = internal("90", Map.of());
    String many =
        instant(
            List.of(
                ext("m1", "30", "G1"),
                ext("m2", "60", "G1"),
                ext("m3", "5", "G2"),
                ext("m4", "6", "G3"),
                ext("m5", "7", "G4")),
            "many_to_one",
            List.of(rule),
            "reference",
            false);
    drive(many);
    Reconciliation m = as(() -> reconciliations.get(many));
    assertThat(m.matchedTransactions()).isEqualTo(2);
    assertThat(m.unmatchedTransactions()).isEqualTo(3);
    assertThat(as(() -> queries.get(target)).metaData()).containsEntry("reconciliation_id", many);
  }

  @Test
  void aBrokenPlanFailsTheStepAndTheRunCanBeMarkedFailed() throws SQLException {
    String id =
        instant(
            List.of(ext("e", "1", "r")),
            "many_to_one",
            List.of(rule(c("amount", "equals", "0"))),
            "reference",
            false);
    superuser(
        "UPDATE ledger.reconciliations SET grouping_criteria = 'nope' WHERE reconciliation_id = ?",
        id);
    assertThat(as(() -> runs.begin(id))).isTrue();
    assertThatThrownBy(() -> as(() -> runs.processNext(id)))
        .isInstanceOf(IllegalStateException.class);
    superuser("UPDATE ledger.reconciliations SET strategy = NULL WHERE reconciliation_id = ?", id);
    assertThatThrownBy(() -> as(() -> runs.processNext(id)))
        .isInstanceOf(IllegalStateException.class);
    as(() -> {
      runs.fail(id);
      return null;
    });
    assertThat(as(() -> reconciliations.get(id)).status()).isEqualTo("failed");
    assertThat(runs.openRuns(1000))
        .doesNotContain(new ReconciliationRunService.OpenRun(tenant, id));
  }

  // --- helpers ---

  // Item 18 (08 §4: the reconciliations collection): a run is indexed when it is started and again
  // when it finishes, and the tenant's runs page in start order for a reindex.
  @Test
  void aRunIsIndexedWhenStartedAndWhenItFinishesAndRunsPageForAReindex() throws SQLException {
    String rule = rule(c("amount", "equals", "0.01"));
    String id = instant(List.of(ext("i1", "5", "x")), null, List.of(rule), null, true);
    assertThat(indexEvents(id)).isEqualTo(1);
    superuser(
        "UPDATE ledger.outbox_events SET status = 'completed' WHERE event_type = 'INDEX'"
            + " AND aggregate_type = 'reconciliations' AND aggregate_id = ?",
        id);

    drive(id);
    // One when it moves to in_progress and one when it completes.
    assertThat(indexEvents(id)).isEqualTo(3);

    String second = instant(List.of(ext("i2", "6", "y")), null, List.of(rule), null, true);
    var page = as(() -> reconciliations.list(1000, 0, true));
    List<String> ids = page.data().stream().map(Reconciliation::reconciliationId).toList();
    assertThat(page.totalCount()).isEqualTo((long) ids.size());
    assertThat(ids).endsWith(id, second);
    assertThat(as(() -> reconciliations.list(1, ids.size() - 1, false)).data())
        .extracting(Reconciliation::reconciliationId)
        .containsExactly(second);
  }

  private static int indexEvents(String reconciliationId) throws SQLException {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps =
            c.prepareStatement(
                "SELECT count(*) FROM ledger.outbox_events WHERE event_type = 'INDEX'"
                    + " AND aggregate_type = 'reconciliations' AND aggregate_id = ?")) {
      ps.setString(1, reconciliationId);
      try (java.sql.ResultSet rs = ps.executeQuery()) {
        rs.next();
        return rs.getInt(1);
      }
    }
  }

  void drive(String id) {
    as(() -> {
      if (runs.begin(id)) {
        while (runs.processNext(id)) {
          // next step
        }
        runs.complete(id);
      }
      return null;
    });
  }

  String start(
      String upload, @Nullable String strategy, List<String> ruleIds, @Nullable String grouping) {
    return as(() ->
        reconciliations.start(upload, new StartReconciliation(strategy, ruleIds, grouping, false)));
  }

  String instant(
      List<InstantExternalRecord> records,
      @Nullable String strategy,
      List<String> ruleIds,
      @Nullable String grouping,
      boolean dryRun) {
    return as(() ->
        reconciliations.startInstant(
            records, new StartReconciliation(strategy, ruleIds, grouping, dryRun)));
  }

  InstantExternalRecord ext(@Nullable String id, String amount, String reference) {
    return new InstantExternalRecord(
        id, new BigDecimal(amount), "USD", reference, "line", now, "bank");
  }

  String rule(MatchingCriterion... criteria) {
    return as(() -> rules.create(new NewMatchingRule("r", null, List.of(criteria)))).ruleId();
  }

  static MatchingCriterion c(String field, String operator, @Nullable String drift) {
    return new MatchingCriterion(
        field, operator, null, null, drift == null ? null : new BigDecimal(drift));
  }

  String balance() {
    return as(() ->
            balances.create(
                new NewBalance(ledger, "USD", null, null, null, false, "FIFO", Map.of())))
        .balanceId();
  }

  String internal(String amount, Map<String, Object> meta) {
    return as(() ->
            transactions.record(
                new NewTransaction(
                    new BigDecimal(amount),
                    null,
                    100,
                    "ref_" + UUID.randomUUID(),
                    "internal",
                    "USD",
                    src,
                    dst,
                    true,
                    BigDecimal.ZERO,
                    false,
                    false,
                    true,
                    null,
                    null,
                    null,
                    null,
                    meta)))
        .transactionId();
  }

  <T> T as(Supplier<T> work) {
    return TenantContext.callAs(tenant, work::get);
  }

  static void assertCode(Runnable call, ErrorCode code) {
    assertThatThrownBy(call::run)
        .isInstanceOfSatisfying(LedgerException.class, e -> assertThat(e.code()).isEqualTo(code));
  }

  static void superuser(String sql, String... args) throws SQLException {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps = c.prepareStatement(sql)) {
      for (int i = 0; i < args.length; i++) {
        ps.setString(i + 1, args[i]);
      }
      ps.executeUpdate();
    }
  }
}
