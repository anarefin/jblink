package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.ServiceTestApplication;
import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.NotFoundException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.DryRunService;
import com.jblink.ledger.service.InflightService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.RefundService;
import com.jblink.ledger.service.SplitTransactionService;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.TransactionService;
import com.jblink.ledger.service.model.BulkInflightItem;
import com.jblink.ledger.service.model.BulkPreview;
import com.jblink.ledger.service.model.Distribution;
import com.jblink.ledger.service.model.InflightAction;
import com.jblink.ledger.service.model.InflightActionRequest;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewBulkTransaction;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.NewSplitTransaction;
import com.jblink.ledger.service.model.NewTenant;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.service.model.RefundRequest;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.service.model.TransactionPreview;
import com.jblink.ledger.service.model.TransactionPreview.LegProjection;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

/**
 * {@link DryRunService} against PostgreSQL (03 §10): each preview agrees with what the real path
 * does, and leaves the tenant's transaction, outbox and balance rows (and balance versions) as they
 * were. Ports Jblink {@code transaction_dryrun_test.go}. Amounts are at precision 100.
 */
@SpringBootTest(
    classes = ServiceTestApplication.class,
    properties = {"spring.flyway.enabled=false", "ledger.tenancy.master-key-bcrypt-cost=4"})
@Import(LedgerContainersConfiguration.class)
class DryRunServiceIT {

  @Autowired DryRunService dryRuns;
  @Autowired TransactionService transactions;
  @Autowired SplitTransactionService splits;
  @Autowired InflightService inflight;
  @Autowired RefundService refunds;
  @Autowired BalanceService balances;
  @Autowired LedgerService ledgers;
  @Autowired TenantService tenants;

  String tenant;
  String ledger;
  String src;
  String dst;

  @BeforeEach
  void tenant() {
    tenant = tenants.create(NewTenant.named("dry-runs", null)).tenant().tenantId();
    ledger = as(() -> ledgers.create(new NewLedger("ops", Map.of()))).ledgerId();
    src = balance();
    dst = balance();
  }

  // TestPreviewTransactionProjectsWithoutWriting,
  // TestPreviewTransactionAvailabilityHonoursInflight.
  @Test
  void aSyncTransferIsProjectedAndNothingIsWritten() {
    fund(src, "100");
    hold("20", src, dst);
    String before = footprint();

    TransactionPreview p = preview(txn("30", src, dst).build());

    assertThat(p.wouldApply()).isTrue();
    assertThat(p.status()).isEqualTo(TransactionStatus.APPLIED);
    assertThat(p.preciseAmount()).isEqualTo(BigInteger.valueOf(3000));
    assertThat(p.amount()).isEqualByComparingTo("30");
    assertThat(p.balances()).hasSize(2);
    var source = p.balances().getFirst();
    assertThat(source.currentAvailable()).isEqualTo(BigInteger.valueOf(8000));
    assertThat(source.resultingAvailable()).isEqualTo(BigInteger.valueOf(5000));
    assertThat(p.balances().get(1).resulting().balance()).isEqualTo(BigInteger.valueOf(3000));
    assertThat(footprint()).isEqualTo(before);

    TransactionPreview held = preview(txn("90", src, dst).build());
    assertThat(held.wouldApply()).isFalse();
    assertThat(held.status()).isNull();
    assertThat(held.rejection().code()).isEqualTo(ErrorCode.TXN_INSUFFICIENT_FUNDS);
    assertThat(held.balances().getFirst().resulting())
        .isEqualTo(held.balances().getFirst().current());
  }

  // TestPreviewTransactionZeroAmountIsRejected, TestPreviewTransactionRejectsReferenceInUse.
  @Test
  void amountAndReferenceFailuresAreRejections() {
    NewTransaction zero =
        new NewTransaction(
            null,
            BigInteger.ZERO,
            100,
            ref(),
            "t",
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
            Map.of());
    assertThat(preview(zero).rejection().code()).isEqualTo(ErrorCode.TXN_INVALID_AMOUNT);

    NewTransaction used = txn("1", src, dst).allowOverdraft().build();
    Transaction stored = as(() -> transactions.record(used));
    TransactionPreview replay = preview(used);
    assertThat(replay.wouldApply()).isFalse();
    assertThat(replay.rejection()).isNull();
    assertThat(replay.notes()).anyMatch(n -> n.contains(stored.transactionId()));

    NewTransaction different = txn("2", src, dst).reference(used.reference()).build();
    assertThat(preview(different).rejection().code()).isEqualTo(ErrorCode.TXN_IDEMPOTENCY_MISMATCH);
  }

  // A queued request is projected as the worker applies it; scheduled_for is only noted.
  @Test
  void aQueuedTransferIsProjectedAsTheWorkerAppliesIt() {
    String before = footprint();
    NewTransaction queued = txn("10", "@World", dst).allowOverdraft().skipQueue(false).build();
    NewTransaction scheduled =
        new NewTransaction(
            queued.amount(),
            null,
            100,
            ref(),
            "t",
            "USD",
            src,
            dst,
            false,
            BigDecimal.ZERO,
            false,
            false,
            false,
            null,
            Instant.parse("2030-01-01T00:00:00Z"),
            null,
            null,
            Map.of());

    TransactionPreview p = preview(queued);
    TransactionPreview s = preview(scheduled);

    assertThat(p.wouldApply()).isTrue();
    assertThat(p.balances().getFirst().virtual()).isTrue();
    assertThat(p.notes()).anyMatch(n -> n.contains("skip_queue is false"));
    assertThat(s.rejection().code()).isEqualTo(ErrorCode.TXN_INSUFFICIENT_FUNDS);
    assertThat(s.notes()).anyMatch(n -> n.contains("scheduled_for"));
    assertThat(footprint()).isEqualTo(before);

    NewTransaction eur = txn("1", src, dst).currency("EUR").skipQueue(false).build();
    assertThat(preview(eur).rejection().message()).contains("currency mismatch");
    assertThatThrownBy(() -> preview(txn("1", "bln_absent", dst).skipQueue(false).build()))
        .isInstanceOf(NotFoundException.class);
  }

  // Ticket 16, D-14: the sync projection subtracts queued debits; an unlimited overdraft skips it.
  @Test
  void theSyncProjectionHonoursTheQueuedDebitGuard() {
    fund(src, "100");
    as(() -> transactions.record(txn("80", src, dst).skipQueue(false).build()));

    TransactionPreview guarded = preview(txn("50", src, dst).build());
    assertThat(guarded.rejection().code()).isEqualTo(ErrorCode.TXN_INSUFFICIENT_FUNDS);
    assertThat(guarded.balances().getFirst().queuedDebit()).isEqualTo(BigInteger.valueOf(8000));
    assertThat(guarded.balances().getFirst().currentAvailable())
        .isEqualTo(BigInteger.valueOf(2000));

    assertThat(preview(txn("50", src, dst).skipQueue(false).build()).wouldApply()).isTrue();
    assertThat(preview(txn("500", src, dst).allowOverdraft().build()).wouldApply()).isTrue();
  }

  // TestPreviewTransactionVirtualIndicatorIsNotCreated; a source and destination resolving to one
  // balance conflicts as the real sync write does.
  @Test
  void indicatorsAreVirtualUntilTheyExist() {
    String indicator = "@dry_" + UUID.randomUUID().toString().substring(0, 8);
    TransactionPreview p = preview(txn("5", "@World", indicator).allowOverdraft().build());
    assertThat(p.wouldApply()).isTrue();
    assertThat(p.balances()).allMatch(TransactionPreview.BalanceProjection::virtual);
    assertThatThrownBy(() -> as(() -> balances.getByIndicator(indicator, "USD")))
        .isInstanceOf(NotFoundException.class);

    fund(dst, "1");
    String world = as(() -> balances.getByIndicator("@World", "USD")).balanceId();
    TransactionPreview self = preview(txn("1", "@World", world).allowOverdraft().build());
    assertThat(self.rejection().code()).isEqualTo(ErrorCode.GEN_CONFLICT);
  }

  // SP-1: a sync split's legs sum to the total; it stops at a failing leg; a zero leg is dropped.
  @Test
  void syncSplitsAreProjectedLegByLeg() {
    String a = balance();
    String b = balance();
    String before = footprint();
    TransactionPreview p =
        as(() ->
            dryRuns.split(
                destinations(
                    txn("100", src, "").allowOverdraft().build(),
                    new Distribution(a, "50%", "", ""),
                    new Distribution(b, "left", "", ""))));
    assertThat(p.wouldApply()).isTrue();
    assertThat(p.legs())
        .extracting(LegProjection::preciseAmount)
        .containsExactly(BigInteger.valueOf(5000), BigInteger.valueOf(5000));
    assertThat(footprint()).isEqualTo(before);

    TransactionPreview zero =
        as(() ->
            dryRuns.split(
                destinations(
                    txn("100", src, "").allowOverdraft().build(),
                    new Distribution(a, "100%", "", ""),
                    new Distribution(b, "left", "", ""))));
    assertThat(zero.legs()).hasSize(1);
    assertThat(zero.notes()).anyMatch(n -> n.contains("is zero and is dropped"));

    fund(src, "10");
    TransactionPreview stopped =
        as(() ->
            dryRuns.split(
                destinations(
                    txn("30", src, "").atomic().build(),
                    new Distribution(a, "10", "", ""),
                    new Distribution(b, "left", "", ""))));
    assertThat(stopped.rejection().code()).isEqualTo(ErrorCode.TXN_INSUFFICIENT_FUNDS);
    assertThat(stopped.legs()).hasSize(1);
    assertThat(stopped.notes()).anyMatch(n -> n.contains("(atomic)"));

    TransactionPreview bad =
        as(() ->
            dryRuns.split(
                destinations(
                    txn("30", src, "").build(),
                    new Distribution(a, "left", "", ""),
                    new Distribution(b, "left", "", ""))));
    assertThat(bad.rejection().code()).isEqualTo(ErrorCode.TXN_INVALID_DISTRIBUTION);
  }

  // A queued split is accepted whole, then each leg is projected on its own.
  @Test
  void queuedSplitsAreProjectedLegsIndependently() {
    fund(src, "10");
    String a = balance();
    NewTransaction base = txn("10", src, "").skipQueue(false).build();
    TransactionPreview p =
        as(() ->
            dryRuns.split(
                destinations(
                    base,
                    new Distribution(a, "100%", "", ""),
                    new Distribution(dst, "left", "", ""))));
    assertThat(p.wouldApply()).isFalse();
    assertThat(p.rejection().message()).isEqualTo(QueuedTransactionProcessorImpl.ZERO_AMOUNT);
    assertThat(p.legs()).hasSize(1);
    assertThat(p.notes()).anyMatch(n -> n.contains("each leg is queued"));

    as(() -> transactions.record(txn("1", src, dst).reference(base.reference() + "_2").build()));
    TransactionPreview taken =
        as(() ->
            dryRuns.split(
                destinations(
                    base,
                    new Distribution(a, "50%", "", ""),
                    new Distribution(dst, "left", "", ""))));
    assertThat(taken.rejection().code()).isEqualTo(ErrorCode.TXN_DUPLICATE_REFERENCE);
  }

  // TestDryRunRefundProjectsReversal at the service seam, and a split parent.
  @Test
  void refundsAreProjectedAsTheRealRefund() {
    Transaction paid = as(() -> transactions.record(txn("40", src, dst).allowOverdraft().build()));
    String before = footprint();
    TransactionPreview p = refund(paid.transactionId(), true);
    assertThat(p.wouldApply()).isTrue();
    assertThat(p.reference()).isEqualTo(paid.transactionId() + "_refund");
    assertThat(p.balances().getFirst().balanceId()).isEqualTo(dst);
    assertThat(refund(paid.transactionId(), false).wouldApply()).isTrue();
    assertThat(footprint()).isEqualTo(before);

    as(() -> refunds.refund(new RefundRequest(paid.transactionId(), true, null, Map.of(), false)));
    assertThat(refund(paid.transactionId(), true).rejection().code())
        .isEqualTo(ErrorCode.TXN_ALREADY_REFUNDED);

    Transaction queued =
        as(() -> transactions.record(txn("5", src, dst).allowOverdraft().skipQueue(false).build()));
    TransactionPreview behind = refund(queued.transactionId(), true);
    assertThat(behind.wouldApply()).isTrue();
    assertThat(behind.notes()).anyMatch(n -> n.contains("is still queued"));

    String a = balance();
    var split =
        as(() ->
            splits.record(
                destinations(
                    txn("10", src, "").allowOverdraft().build(),
                    new Distribution(a, "50%", "", ""),
                    new Distribution(dst, "left", "", ""))));
    TransactionPreview legs = refund(split.transaction().transactionId(), true);
    assertThat(legs.wouldApply()).isTrue();
    assertThat(legs.legs()).hasSize(2);
    assertThat(legs.preciseAmount()).isEqualTo(BigInteger.valueOf(1000));

    assertThatThrownBy(() -> refund("txn_absent", true)).isInstanceOf(NotFoundException.class);
    Transaction hold = hold("1", src, dst);
    assertThat(refund(hold.transactionId(), true).rejection().code())
        .isEqualTo(ErrorCode.TXN_INVALID_STATUS_ACTION);
  }

  // TestDryRunInflight*: commit, void, the amount rules, a split hold's legs, a queued replay.
  @Test
  void inflightActionsAreProjectedAsTheRealSettlement() {
    Transaction hold = hold("100", src, dst);
    String before = footprint();
    TransactionPreview commit = act(hold.transactionId(), InflightAction.COMMIT, "30", true, null);
    assertThat(commit.wouldApply()).isTrue();
    assertThat(commit.status()).isEqualTo(TransactionStatus.APPLIED);
    assertThat(commit.preciseAmount()).isEqualTo(BigInteger.valueOf(3000));
    assertThat(act(hold.transactionId(), InflightAction.VOID, "5", false, null).preciseAmount())
        .isEqualTo(BigInteger.valueOf(10_000));
    assertThat(
            act(hold.transactionId(), InflightAction.COMMIT, "101", true, null).rejection().code())
        .isEqualTo(ErrorCode.TXN_COMMIT_AMOUNT_EXCEEDED);
    assertThat(
            act(hold.transactionId(), InflightAction.COMMIT, "101", false, null).rejection().code())
        .isEqualTo(ErrorCode.TXN_COMMIT_AMOUNT_EXCEEDED);
    assertThat(footprint()).isEqualTo(before);

    as(() ->
        inflight.act(
            new InflightActionRequest(
                hold.transactionId(), InflightAction.COMMIT, null, null, "settle-1", true)));
    TransactionPreview replay =
        act(hold.transactionId(), InflightAction.COMMIT, null, false, "settle-1");
    assertThat(replay.wouldApply()).isFalse();
    assertThat(replay.notes()).anyMatch(n -> n.contains("replays"));
    TransactionPreview replaySync =
        act(hold.transactionId(), InflightAction.COMMIT, null, true, "settle-1");
    assertThat(replaySync.notes()).anyMatch(n -> n.contains("already settled"));
    assertThat(act(hold.transactionId(), InflightAction.VOID, null, true, null).rejection().code())
        .isEqualTo(ErrorCode.TXN_ALREADY_COMMITTED);

    String a = balance();
    var split =
        as(() ->
            splits.record(
                destinations(
                    txn("10", src, "").allowOverdraft().inflight().build(),
                    new Distribution(a, "50%", "", ""),
                    new Distribution(dst, "left", "", ""))));
    TransactionPreview legs =
        act(split.transaction().transactionId(), InflightAction.VOID, null, true, null);
    assertThat(legs.wouldApply()).isTrue();
    assertThat(legs.legs()).hasSize(2);
    assertThat(legs.preciseAmount()).isEqualTo(BigInteger.valueOf(1000));

    Transaction paid = as(() -> transactions.record(txn("1", src, dst).allowOverdraft().build()));
    assertThat(
            act(paid.transactionId(), InflightAction.COMMIT, null, true, null).rejection().code())
        .isEqualTo(ErrorCode.TXN_NOT_INFLIGHT);
    assertThatThrownBy(() -> act("txn_absent", InflightAction.COMMIT, null, true, null))
        .isInstanceOf(NotFoundException.class);
  }

  // TestDryRunBulk*: cumulative stops at the first failure; queued items are independent.
  @Test
  void bulkBatchesAreProjectedInOrder() {
    fund(src, "100");
    List<NewTransaction> items =
        List.of(
            txn("60", src, dst).build(), txn("60", src, dst).build(), txn("10", src, dst).build());
    String before = footprint();

    BulkPreview atomic =
        as(() -> dryRuns.bulk(new NewBulkTransaction(items, false, true, false, true)));
    assertThat(atomic.cumulative()).isTrue();
    assertThat(atomic.results())
        .extracting(TransactionPreview::wouldApply)
        .containsExactly(true, false, false);
    assertThat(atomic.notes()).anyMatch(n -> n.contains("(atomic)"));
    assertThat(atomic.balances().getFirst().resulting().balance())
        .isEqualTo(BigInteger.valueOf(4000));

    BulkPreview plain =
        as(() -> dryRuns.bulk(new NewBulkTransaction(items, true, false, true, true)));
    assertThat(plain.notes()).anyMatch(n -> n.contains("stay applied"));
    assertThat(plain.results().getFirst().status()).isEqualTo(TransactionStatus.INFLIGHT);

    List<NewTransaction> queued =
        List.of(
            txn("60", src, dst).skipQueue(false).build(),
            txn("60", src, "bln_absent").skipQueue(false).build());
    BulkPreview independent =
        as(() -> dryRuns.bulk(new NewBulkTransaction(queued, false, false, false, false)));
    assertThat(independent.cumulative()).isFalse();
    assertThat(independent.balances()).isEmpty();
    assertThat(independent.results().get(1).rejection().code()).isEqualTo(ErrorCode.BAL_NOT_FOUND);
    assertThat(footprint()).isEqualTo(before);
  }

  @Test
  void bulkInflightItemsAreProjectedIndependently() {
    Transaction hold = hold("10", src, dst);
    BulkPreview p =
        as(() ->
            dryRuns.bulkInflight(
                InflightAction.COMMIT,
                List.of(
                    BulkInflightItem.of(hold.transactionId()),
                    BulkInflightItem.of(hold.transactionId()),
                    BulkInflightItem.of("txn_absent")),
                false));
    assertThat(p.results())
        .extracting(TransactionPreview::wouldApply)
        .containsExactly(true, true, false);
    assertThat(p.results().get(2).rejection().code()).isEqualTo(ErrorCode.TXN_NOT_FOUND);
    assertThat(p.notes()).anyMatch(n -> n.contains("appears more than once"));
  }

  // ---------------------------------------------------------------------------------------------

  private TransactionPreview preview(NewTransaction t) {
    return as(() -> dryRuns.transaction(t));
  }

  private TransactionPreview refund(String id, boolean skipQueue) {
    return as(() -> dryRuns.refund(new RefundRequest(id, skipQueue, null, Map.of(), true)));
  }

  private TransactionPreview act(
      String id, InflightAction action, String amount, boolean skipQueue, String reference) {
    return as(() ->
        dryRuns.inflight(
            new InflightActionRequest(
                id,
                action,
                amount == null ? null : new BigDecimal(amount),
                null,
                reference,
                skipQueue)));
  }

  private static NewSplitTransaction destinations(NewTransaction t, Distribution... legs) {
    return new NewSplitTransaction(t, List.of(), List.of(legs));
  }

  private static TransactionServiceIT.Builder txn(String amount, String from, String to) {
    return TransactionServiceIT.txn(amount, from, to);
  }

  private void fund(String id, String amount) {
    as(() -> transactions.record(txn(amount, "@World", id).allowOverdraft().build()));
  }

  private Transaction hold(String amount, String from, String to) {
    return as(() -> transactions.record(txn(amount, from, to).allowOverdraft().inflight().build()));
  }

  private static String ref() {
    return "ref_" + UUID.randomUUID();
  }

  /** The tenant's transaction, outbox and balance rows, and its balance versions. */
  private String footprint() {
    return "%d/%d/%d/%d"
        .formatted(
            count("SELECT count(*) FROM ledger.transactions WHERE tenant_id = ?"),
            count("SELECT count(*) FROM ledger.outbox_events WHERE tenant_id = ?"),
            count("SELECT count(*) FROM ledger.balances WHERE tenant_id = ?"),
            count("SELECT coalesce(sum(version), 0) FROM ledger.balances WHERE tenant_id = ?"));
  }

  private long count(String sql) {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps = c.prepareStatement(sql)) {
      ps.setString(1, tenant);
      try (ResultSet rs = ps.executeQuery()) {
        rs.next();
        return rs.getLong(1);
      }
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  private String balance() {
    return as(() ->
            balances.create(
                new NewBalance(ledger, "USD", null, null, null, false, "FIFO", Map.of())))
        .balanceId();
  }

  private <T> T as(Supplier<T> call) {
    return TenantContext.callAs(tenant, call::get);
  }
}
