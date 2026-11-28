package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.ServiceTestApplication;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.BalanceHistoryService;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.BalanceSnapshotService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.TransactionService;
import com.jblink.ledger.service.model.BalanceAtTime;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.NewTenant;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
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
 * Balance at a past instant (03 §12) against PostgreSQL, including backdated rows ({@code
 * effective_date}) on both sides of a snapshot (10 §4). Ports Jblink {@code
 * database/balance_at_time_test.go}, {@code balance_at_time_snapshot_test.go} and {@code
 * effective_date_test.go}.
 */
@SpringBootTest(
    classes = ServiceTestApplication.class,
    properties = {"spring.flyway.enabled=false", "ledger.tenancy.master-key-bcrypt-cost=4"})
@Import(LedgerContainersConfiguration.class)
class BalanceHistoryServiceIT {

  @Autowired BalanceHistoryService history;
  @Autowired BalanceSnapshotService snapshots;
  @Autowired TransactionService transactions;
  @Autowired BalanceService balances;
  @Autowired LedgerService ledgers;
  @Autowired TenantService tenants;

  String tenant;
  String ledger;
  Instant now;

  @BeforeEach
  void tenant() {
    tenant = tenants.create(NewTenant.named("history", null)).tenant().tenantId();
    ledger = as(() -> ledgers.create(new NewLedger("history", Map.of()))).ledgerId();
    now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
  }

  // TestGetBalanceAtTime (from source): rows effective after t are left out, backdated rows count.
  @Test
  void fromSourceReplaysEveryAppliedRowEffectiveByTheTimestamp() {
    String b = balance();
    transfer("@World", b, "100", now.minus(Duration.ofDays(3)));
    transfer(b, "@Fees", "30", now.minus(Duration.ofDays(1)));
    transfer("@World", b, "50", now.plus(Duration.ofDays(2)));

    assertAt(b, now.minus(Duration.ofDays(4)), true, 0, 0);
    assertAt(b, now.minus(Duration.ofDays(2)), true, 10_000, 0);
    assertAt(b, now, true, 10_000, 3_000);
    assertAt(b, now.plus(Duration.ofDays(3)), true, 15_000, 3_000);
  }

  // TestGetBalanceAtTime_WithSnapshot: both backdating cases around a snapshot.
  @Test
  void theSnapshotPathAddsBackdatedRowsAfterItAndSubtractsRowsEffectiveAfterTheTimestamp() {
    String b = balance();
    transfer("@World", b, "100", null);
    // In the snapshot, but effective after t.
    transfer(b, "@Fees", "30", now.plus(Duration.ofDays(10)));
    as(() -> snapshots.takeSnapshots(1000));
    // Applied after the snapshot, but effective before t.
    transfer("@World", b, "50", now.minus(Duration.ofDays(1)));
    // Applied after the snapshot and effective after t.
    transfer("@World", b, "7", now.plus(Duration.ofDays(20)));

    Instant t = now.plus(Duration.ofDays(1));
    BalanceAtTime snapshot = assertAt(b, t, false, 15_000, 0);
    assertThat(as(() -> history.balanceAt(b, t, true)))
        .isEqualTo(new BalanceAtTime(b, "USD", snapshot.creditBalance(), BigInteger.ZERO, t, true));

    Instant later = now.plus(Duration.ofDays(30));
    assertAt(b, later, false, 15_700, 3_000);
    assertAt(b, later, true, 15_700, 3_000);
  }

  // A snapshot taken after t is not usable: the replay starts from zero.
  @Test
  void aTimestampBeforeEverySnapshotStartsFromZero() {
    String b = balance();
    transfer("@World", b, "100", now.minus(Duration.ofDays(2)));
    as(() -> snapshots.takeSnapshots(1000));

    assertAt(b, now.minus(Duration.ofDays(1)), false, 10_000, 0);
    assertAt(b, now.minus(Duration.ofDays(3)), false, 0, 0);
  }

  // 03 §12 step 1: the latest snapshot at or before t with a last_tx_seq is the start point.
  @Test
  void theLatestSnapshotWithASequenceIsTheStartPoint() throws SQLException {
    String b = balance();
    Transaction first = transfer("@World", b, "100", now.minus(Duration.ofDays(5)));
    long seq = sequenceOf(first.transactionId());
    // Deliberately wrong values: only the snapshot path can produce them.
    snapshot(b, now.minus(Duration.ofDays(3)), 777, 0, seq);
    snapshot(b, now.minus(Duration.ofDays(2)), 555, 0, null);
    transfer("@World", b, "1", now.minus(Duration.ofDays(1)));

    assertAt(b, now, false, 877, 0);
    assertAt(b, now, true, 10_100, 0);
  }

  @Test
  void anUnknownOrForeignBalanceIsNotFound() {
    String b = balance();
    String other = tenants.create(NewTenant.named("other", null)).tenant().tenantId();

    assertCode(() -> as(() -> history.balanceAt("bln_missing", now, false)));
    assertCode(() -> TenantContext.callAs(other, () -> history.balanceAt(b, now, false)));
  }

  private BalanceAtTime assertAt(String b, Instant t, boolean fromSource, long credit, long debit) {
    BalanceAtTime at = as(() -> history.balanceAt(b, t, fromSource));
    assertThat(at)
        .isEqualTo(
            new BalanceAtTime(
                b, "USD", BigInteger.valueOf(credit), BigInteger.valueOf(debit), t, fromSource));
    assertThat(at.balance()).isEqualTo(BigInteger.valueOf(credit - debit));
    return at;
  }

  private Transaction transfer(
      String source, String destination, String amount, @Nullable Instant effective) {
    return as(() ->
        transactions.record(
            new NewTransaction(
                new BigDecimal(amount),
                null,
                100,
                "ref_" + UUID.randomUUID(),
                "history",
                "USD",
                source,
                destination,
                true,
                BigDecimal.ZERO,
                false,
                false,
                true,
                effective,
                null,
                null,
                null,
                Map.of())));
  }

  private String balance() {
    return as(() ->
            balances.create(
                new NewBalance(ledger, "USD", null, 100L, null, false, "FIFO", Map.of())))
        .balanceId();
  }

  private void snapshot(String b, Instant at, long credit, long debit, @Nullable Long seq)
      throws SQLException {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps =
            c.prepareStatement(
                "INSERT INTO ledger.balance_snapshots (tenant_id, balance_id, ledger_id, balance,"
                    + " credit_balance, debit_balance, inflight_balance, inflight_credit_balance,"
                    + " inflight_debit_balance, currency, snapshot_time, last_tx_seq)"
                    + " SELECT tenant_id, balance_id, ledger_id, ?, ?, ?, 0, 0, 0, currency, ?, ?"
                    + " FROM ledger.balances WHERE balance_id = ?")) {
      ps.setLong(1, credit - debit);
      ps.setLong(2, credit);
      ps.setLong(3, debit);
      ps.setTimestamp(4, Timestamp.from(at));
      ps.setObject(5, seq);
      ps.setString(6, b);
      assertThat(ps.executeUpdate()).isOne();
    }
  }

  private static long sequenceOf(String transactionId) throws SQLException {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps =
            c.prepareStatement("SELECT id FROM ledger.transactions WHERE transaction_id = ?")) {
      ps.setString(1, transactionId);
      try (var rs = ps.executeQuery()) {
        rs.next();
        return rs.getLong(1);
      }
    }
  }

  private <T> T as(Supplier<T> work) {
    return TenantContext.callAs(tenant, work::get);
  }

  private static void assertCode(Runnable call) {
    assertThatThrownBy(call::run)
        .isInstanceOfSatisfying(
            LedgerException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.BAL_NOT_FOUND));
  }
}
