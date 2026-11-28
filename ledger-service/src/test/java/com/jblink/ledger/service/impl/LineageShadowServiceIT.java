package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.ServiceTestApplication;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.IdentityService;
import com.jblink.ledger.service.InflightService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.LineageProcessor;
import com.jblink.ledger.service.LineageQueryService;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.TransactionService;
import com.jblink.ledger.service.model.Balance;
import com.jblink.ledger.service.model.BalanceLineage;
import com.jblink.ledger.service.model.IdentityFields;
import com.jblink.ledger.service.model.InflightAction;
import com.jblink.ledger.service.model.InflightActionRequest;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.NewTenant;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.service.model.TransactionLineage;
import com.jblink.ledger.service.outbox.OutboxDeferral;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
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
import tools.jackson.databind.json.JsonMapper;

/**
 * Ticket 38 at the service seam (08 §6; 05 §3, §5): the {@code shadow_commit} / {@code shadow_void}
 * events written by inflight commits and voids, delivered by hand to the {@link LineageProcessor}
 * (the relay is not running here), and the lineage reads. Amounts are minor units at precision 100.
 */
@SpringBootTest(
    classes = ServiceTestApplication.class,
    properties = {
      "spring.flyway.enabled=false",
      "ledger.tenancy.master-key-bcrypt-cost=4",
      "ledger.tokenization.local-secret=lineage-shadow-it-secret-32bytes"
    })
@Import(LedgerContainersConfiguration.class)
class LineageShadowServiceIT {

  static final JsonMapper JSON = JsonMapper.builder().build();

  @Autowired TenantService tenants;
  @Autowired LedgerService ledgers;
  @Autowired BalanceService balances;
  @Autowired IdentityService identities;
  @Autowired TransactionService transactions;
  @Autowired InflightService inflight;
  @Autowired LineageProcessor processor;
  @Autowired LineageQueryService queries;

  String tenant;
  String ledger;
  String alice;
  String merchant;

  @BeforeEach
  void tenant() {
    tenant = tenants.create(NewTenant.named("lineage-shadow", null)).tenant().tenantId();
    ledger = as(() -> ledgers.create(new NewLedger("ops", Map.of()))).ledgerId();
    String identity =
        as(() ->
                identities.create(
                    new IdentityFields(
                        null, "Lineage", null, null, null, null, null, null, null, null, null, null,
                        null, null, null, null, Map.of())))
            .identityId();
    alice =
        as(() ->
                balances.create(
                    new NewBalance(ledger, "USD", identity, null, null, true, "FIFO", Map.of())))
            .balanceId();
    merchant =
        as(() ->
                balances.create(
                    new NewBalance(ledger, "USD", null, null, null, false, "FIFO", Map.of())))
            .balanceId();
  }

  @Test
  void aCreditHoldsShadowFollowsItsPartialCommitAndTheRest() {
    Transaction hold = record("@world", alice, "100", true, "stripe");
    String holdId = hold.transactionId();
    deliver(holdId);
    Transaction shadowTxn = queries(holdId).shadowTransactions().getFirst();
    assertThat(shadowTxn.reference()).isEqualTo(hold.reference() + "_shadow_stripe");

    String commit = act(holdId, InflightAction.COMMIT, 4000L);
    String work = holdId + "_" + commit + "_shadow_commit";
    deliver(work);
    BalanceLineage.Provider stripe = provider("stripe");
    assertThat(stripe.amount()).isEqualTo(BigInteger.valueOf(4000));
    assertThat(stripe.available()).isEqualTo(BigInteger.valueOf(4000));

    // Delivered again: no second commit (CG-3).
    redeliver(work);
    assertThat(provider("stripe").amount()).isEqualTo(BigInteger.valueOf(4000));

    String rest = act(holdId, InflightAction.COMMIT, null);
    deliver(holdId + "_" + rest + "_shadow_commit");
    BalanceLineage lineage = as(() -> queries.balanceLineage(alice));
    assertThat(lineage.totalWithLineage()).isEqualTo(BigInteger.valueOf(10000));
    assertThat(lineage.aggregateBalanceId()).isNotEmpty();

    // The shadow and its two commits all name the hold.
    assertThat(queries(holdId).shadowTransactions()).hasSize(3);
    assertThat(queries(holdId).fundAllocation()).isNull();
  }

  @Test
  void aDebitHoldIsShadowedByInflightReleasesThatAVoidReleases() {
    Transaction credit = record("@world", alice, "50", false, "stripe");
    deliver(credit.transactionId());
    Transaction hold = record(alice, merchant, "30", true, null);
    deliver(hold.transactionId());
    // The inflight release reserves the funds, but nothing is spent yet.
    assertThat(provider("stripe").spent()).isZero();
    assertThat(queries(hold.transactionId()).fundAllocation())
        .singleElement()
        .satisfies(e -> assertThat(e).containsEntry("provider", "stripe"));

    String partial = act(hold.transactionId(), InflightAction.COMMIT, 1000L);
    deliver(hold.transactionId() + "_" + partial + "_shadow_commit");
    assertThat(provider("stripe").spent()).isEqualTo(BigInteger.valueOf(1000));

    String voided = act(hold.transactionId(), InflightAction.VOID, null);
    deliver(hold.transactionId() + "_" + voided + "_shadow_void");
    BalanceLineage.Provider stripe = provider("stripe");
    assertThat(stripe.spent()).isEqualTo(BigInteger.valueOf(1000));
    assertThat(stripe.available()).isEqualTo(BigInteger.valueOf(4000));
    Balance shadow = as(() -> balances.get(stripe.shadowBalanceId(), false));
    assertThat(shadow.inflightCreditBalance()).isZero();
  }

  // Item 17 (ticket 38 on top of 37): funds an open hold has reserved on a shadow (its
  // inflight_credit_balance) are not allocated again; the next debit moves on by the strategy.
  @Test
  void fundsReservedByAnOpenHoldAreNotAllocatedAgain() {
    deliver(record("@world", alice, "50", false, "stripe").transactionId());
    deliver(record("@world", alice, "40", false, "paypal").transactionId());
    Transaction hold = record(alice, merchant, "30", true, null);
    deliver(hold.transactionId());

    Transaction debit = record(alice, merchant, "30", false, null);
    deliver(debit.transactionId());

    // FIFO: stripe has 50 but 30 are held, so 20 come from it and 10 from paypal.
    assertThat(queries(debit.transactionId()).fundAllocation())
        .extracting(e -> e.get("provider") + "=" + e.get("amount"))
        .containsExactly("stripe=2000", "paypal=1000");
    // The query's "available" (Jblink: not yet spent) still counts the 30 the hold only reserves.
    assertThat(provider("stripe").available()).isEqualTo(BigInteger.valueOf(3000));
    assertThat(provider("paypal").available()).isEqualTo(BigInteger.valueOf(3000));
  }

  @Test
  void aShadowCommitWaitsForTheParentsOwnLineageEvent() {
    Transaction hold = record("@world", alice, "10", true, "stripe");
    String commit = act(hold.transactionId(), InflightAction.COMMIT, null);
    String work = hold.transactionId() + "_" + commit + "_shadow_commit";
    assertThatThrownBy(() -> redeliver(work)).hasMessageContaining("pending");

    deliver(hold.transactionId());
    deliver(work);
    assertThat(provider("stripe").amount()).isEqualTo(BigInteger.valueOf(1000));
  }

  // Item 14 follow-up: a parked parent event is not "still pending": its shadow work fails as a
  // counted attempt (and so parks) instead of being deferred forever.
  @Test
  void aShadowCommitOfAParkedParentFailsInsteadOfWaiting() {
    Transaction hold = record("@world", alice, "10", true, "stripe");
    String commit = act(hold.transactionId(), InflightAction.COMMIT, null);
    String work = hold.transactionId() + "_" + commit + "_shadow_commit";
    execute(
        "UPDATE ledger.outbox_events SET status = 'failed'"
            + " WHERE tenant_id = ? AND event_type = 'LINEAGE' AND dedup_key = ?",
        tenant,
        hold.transactionId());

    assertThatThrownBy(() -> redeliver(work))
        .isNotInstanceOf(OutboxDeferral.class)
        .hasMessageContaining("parked");
  }

  @Test
  void aShadowCommitReferenceHeldByAnotherRowFailsTheEventLoudly() {
    Transaction hold = record("@world", alice, "10", true, "stripe");
    deliver(hold.transactionId());
    String shadowId = queries(hold.transactionId()).shadowTransactions().getFirst().transactionId();
    String commit = act(hold.transactionId(), InflightAction.COMMIT, null);
    // A client takes the reference the shadow's commit would use.
    record("@world", merchant, "1", false, null, commit + "_" + shadowId);

    String work = hold.transactionId() + "_" + commit + "_shadow_commit";
    assertThatThrownBy(() -> redeliver(work)).hasMessageContaining("is held by a transaction");
    assertThat(provider("stripe").amount()).isZero();
  }

  @Test
  void readsOfUnknownIdsAndUntrackedBalances() {
    assertCode(
        () -> as(() -> queries.balanceLineage("bln_" + UUID.randomUUID())),
        ErrorCode.BAL_NOT_FOUND);
    assertCode(() -> as(() -> queries.balanceLineage(merchant)), ErrorCode.GEN_BAD_REQUEST);
    assertCode(
        () -> as(() -> queries.transactionLineage("txn_" + UUID.randomUUID())),
        ErrorCode.TXN_NOT_FOUND);
    // Another tenant's balance is not found (RLS).
    String other = tenants.create(NewTenant.named("lineage-other", null)).tenant().tenantId();
    assertCode(
        () -> TenantContext.callAs(other, () -> queries.balanceLineage(alice)),
        ErrorCode.BAL_NOT_FOUND);
    Transaction plain = record("@world", merchant, "1", false, null);
    TransactionLineage none = queries(plain.transactionId());
    assertThat(none.fundAllocation()).isNull();
    assertThat(none.shadowTransactions()).isEmpty();
  }

  // ---------------------------------------------------------------- helpers

  private Transaction record(
      String source, String destination, String amount, boolean held, @Nullable String provider) {
    return record(source, destination, amount, held, provider, "ref_" + UUID.randomUUID());
  }

  private Transaction record(
      String source,
      String destination,
      String amount,
      boolean held,
      @Nullable String provider,
      String reference) {
    return as(() ->
        transactions.record(
            new NewTransaction(
                new BigDecimal(amount),
                null,
                100,
                reference,
                "lineage",
                "USD",
                source,
                destination,
                source.startsWith("@"),
                BigDecimal.ZERO,
                held,
                false,
                true,
                null,
                null,
                null,
                null,
                provider == null ? Map.of() : Map.of("JBLINK_LINEAGE_PROVIDER", provider))));
  }

  private String act(String holdId, InflightAction action, @Nullable Long precise) {
    return as(() ->
            inflight.act(
                new InflightActionRequest(
                    holdId,
                    action,
                    null,
                    precise == null ? null : BigInteger.valueOf(precise),
                    null,
                    true)))
        .transaction()
        .transactionId();
  }

  private TransactionLineage queries(String transactionId) {
    return as(() -> queries.transactionLineage(transactionId));
  }

  private BalanceLineage.Provider provider(String name) {
    return as(() -> queries.balanceLineage(alice)).providers().stream()
        .filter(p -> name.equals(p.provider()))
        .findFirst()
        .orElseThrow();
  }

  /**
   * Processes the LINEAGE event under {@code dedupKey} and marks it delivered, as the relay does.
   */
  private void deliver(String dedupKey) {
    redeliver(dedupKey);
    execute(
        "UPDATE ledger.outbox_events SET status = 'completed', processed_at = now()"
            + " WHERE tenant_id = ? AND event_type = 'LINEAGE' AND dedup_key = ?",
        tenant,
        dedupKey);
  }

  @SuppressWarnings("unchecked")
  private void redeliver(String dedupKey) {
    List<String> rows =
        query(
            "SELECT id || '|' || payload::text FROM ledger.outbox_events"
                + " WHERE tenant_id = ? AND event_type = 'LINEAGE' AND dedup_key = ?",
            tenant,
            dedupKey);
    assertThat(rows).as("LINEAGE event %s", dedupKey).hasSize(1);
    String row = rows.getFirst();
    int bar = row.indexOf('|');
    Map<String, Object> payload = JSON.readValue(row.substring(bar + 1), Map.class);
    long id = Long.parseLong(row.substring(0, bar));
    TenantContext.callAs(
        tenant,
        () -> {
          processor.process(id, payload);
          return null;
        });
  }

  private static void assertCode(Runnable call, ErrorCode code) {
    assertThatThrownBy(call::run)
        .isInstanceOfSatisfying(LedgerException.class, e -> assertThat(e.code()).isEqualTo(code));
  }

  private <T> T as(Supplier<T> work) {
    return TenantContext.callAs(tenant, work::get);
  }

  private static void execute(String sql, String... params) {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps = c.prepareStatement(sql)) {
      for (int i = 0; i < params.length; i++) {
        ps.setString(i + 1, params[i]);
      }
      ps.executeUpdate();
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
}
