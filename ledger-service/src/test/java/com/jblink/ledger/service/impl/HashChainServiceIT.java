package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.ServiceTestApplication;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.ChainVerificationService;
import com.jblink.ledger.service.HashChainService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.TransactionService;
import com.jblink.ledger.service.domain.ChainHash;
import com.jblink.ledger.service.model.ChainReport;
import com.jblink.ledger.service.model.ChainStatus;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.NewTenant;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

/**
 * The per-tenant hash chain (03 §13, 02 §2.7, §2.10, §4) against PostgreSQL: sealing in {@code id}
 * order under the {@code chain_state} lock, genesis per tenant, the immutability trigger, RLS (10
 * §6), and verification from genesis. Ports Jblink {@code chain_worker_test.go}.
 */
@SpringBootTest(
    classes = ServiceTestApplication.class,
    properties = {"spring.flyway.enabled=false", "ledger.tenancy.master-key-bcrypt-cost=4"})
@Import(LedgerContainersConfiguration.class)
class HashChainServiceIT {

  static final Instant FUTURE = Instant.parse("2999-01-01T00:00:00Z");

  @Autowired HashChainService chain;
  @Autowired ChainVerificationService verifier;
  @Autowired TransactionService transactions;
  @Autowired BalanceService balances;
  @Autowired LedgerService ledgers;
  @Autowired TenantService tenants;

  String tenant;
  String ledger;

  @BeforeEach
  void tenant() {
    tenant = newTenant();
  }

  // 02 §4: a new tenant's chain starts at the all-zero genesis.
  @Test
  void aNewTenantIsSeededAtGenesis() {
    assertThat(
            rows(
                "SELECT last_seq || ',' || head_hash || ',' || genesis_hash FROM"
                    + " ledger.chain_state WHERE tenant_id = ?",
                tenant))
        .containsExactly("0," + ChainHash.GENESIS + "," + ChainHash.GENESIS);
  }

  // TestChain_SealsTransactions: every row sealed in id order, then idempotent.
  @Test
  void sealsEveryRowInApplyOrderAndASecondPassSealsNothing() {
    String a = balance();
    List<String> ids = new ArrayList<>();
    for (int i = 0; i < 5; i++) {
      ids.add(transfer("@World", a, String.valueOf(10 + i)).transactionId());
    }

    int sealed = as(() -> chain.seal(FUTURE, 1000));

    assertThat(sealed).isEqualTo(5);
    List<String> links =
        rows(
            "SELECT transaction_id || ',' || chain_seq FROM ledger.transactions"
                + " WHERE tenant_id = ? ORDER BY id",
            tenant);
    assertThat(links)
        .containsExactly(
            ids.get(0) + ",1",
            ids.get(1) + ",2",
            ids.get(2) + ",3",
            ids.get(3) + ",4",
            ids.get(4) + ",5");
    assertThat(as(() -> chain.seal(FUTURE, 1000))).isZero();
    assertSealedCorrectly();
    ChainStatus status = as(() -> chain.status(FUTURE));
    assertThat(status.headSeq()).isEqualTo(5);
    assertThat(status.backlog()).isZero();
  }

  @Test
  void eachLinkPointsAtThePreviousHeadAndTheStateAdvances() {
    String a = balance();
    transfer("@World", a, "1");
    transfer("@World", a, "2");
    as(() -> chain.seal(FUTURE, 1000));

    List<String> prevs =
        rows(
            "SELECT chain_prev_hash FROM ledger.transactions WHERE tenant_id = ? ORDER BY"
                + " chain_seq",
            tenant);
    List<String> hashes =
        rows(
            "SELECT chain_hash FROM ledger.transactions WHERE tenant_id = ? ORDER BY chain_seq",
            tenant);
    assertThat(prevs.getFirst()).isEqualTo(ChainHash.GENESIS);
    assertThat(prevs.get(1)).isEqualTo(hashes.getFirst());
    assertThat(
            rows(
                "SELECT last_seq || ',' || head_hash FROM ledger.chain_state WHERE tenant_id = ?",
                tenant))
        .containsExactly("2," + hashes.getLast());
  }

  // 03 §13: only rows older than the cutoff (now - trailing-delay) are sealed; batches are bounded.
  @Test
  void sealsOnlyRowsOlderThanTheCutoffInBoundedBatches() {
    String a = balance();
    for (int i = 0; i < 3; i++) {
      transfer("@World", a, "1");
    }
    assertThat(as(() -> chain.seal(Instant.parse("2000-01-01T00:00:00Z"), 1000))).isZero();
    assertThat(as(() -> chain.status(FUTURE)).backlog()).isEqualTo(3);

    assertThat(as(() -> chain.seal(FUTURE, 2))).isEqualTo(2);
    assertThat(as(() -> chain.seal(FUTURE, 2))).isEqualTo(1);
    assertSealedCorrectly();
  }

  // 02 §2.10: one chain per tenant, each from genesis; no cross-tenant chain_seq collision.
  @Test
  void eachTenantHasItsOwnChainFromGenesis() {
    transfer("@World", balance(), "1");
    as(() -> chain.seal(FUTURE, 1000));
    String other = tenant;
    tenant = newTenant();
    transfer("@World", balance(), "1");
    as(() -> chain.seal(FUTURE, 1000));

    for (String t : List.of(other, tenant)) {
      assertThat(
              rows(
                  "SELECT chain_seq || ',' || chain_prev_hash FROM ledger.transactions"
                      + " WHERE tenant_id = ? AND chain_seq IS NOT NULL",
                  t))
          .containsExactly("1," + ChainHash.GENESIS);
    }
  }

  // 02 §4: a tenant created before ticket 32 gets its chain_state row before sealing.
  @Test
  void aTenantWithoutChainStateGetsOneBeforeSealing() throws SQLException {
    transfer("@World", balance(), "1");
    superuser("DELETE FROM ledger.chain_state WHERE tenant_id = ?", tenant);

    assertThat(as(() -> chain.seal(FUTURE, 1000))).isEqualTo(1);
    assertThat(rows("SELECT last_seq::text FROM ledger.chain_state WHERE tenant_id = ?", tenant))
        .containsExactly("1");
    assertSealedCorrectly();
  }

  // 02 §2.7: sealing writes only the chain columns; any other column of a sealed row is immutable.
  @Test
  void aSealedRowStaysImmutableOutsideTheChainColumns() throws SQLException {
    Transaction t = transfer("@World", balance(), "1");
    as(() -> chain.seal(FUTURE, 1000));

    assertThatThrownBy(() ->
            superuser(
                "UPDATE ledger.transactions SET amount = 2 WHERE transaction_id = ?",
                t.transactionId()))
        .isInstanceOf(SQLException.class)
        .hasMessageContaining("immutable");
    assertThatThrownBy(() ->
            superuser(
                "UPDATE ledger.transactions SET status = 'VOID' WHERE transaction_id = ?",
                t.transactionId()))
        .isInstanceOf(SQLException.class)
        .hasMessageContaining("immutable");
  }

  // TestChain_ConcurrentChainersSerialize: concurrent sealers never share a chain_seq or fork.
  @Test
  void concurrentSealersNeverAssignTheSameSequenceOrForkTheChain() throws Exception {
    String a = balance();
    for (int i = 0; i < 40; i++) {
      transfer("@World", a, "1");
    }
    List<Future<Integer>> runs = new ArrayList<>();
    try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
      for (int w = 0; w < 6; w++) {
        runs.add(
            pool.submit(() ->
                TenantContext.callAs(
                    tenant,
                    () -> {
                      int total = 0;
                      for (int n; (n = chain.seal(FUTURE, 3)) > 0; ) {
                        total += n;
                      }
                      return total;
                    })));
      }
    }
    int total = 0;
    for (Future<Integer> run : runs) {
      total += run.get();
    }

    assertThat(total).isEqualTo(40);
    List<String> seqs =
        rows(
            "SELECT chain_seq::text FROM ledger.transactions WHERE tenant_id = ? ORDER BY id",
            tenant);
    Set<String> distinct = new HashSet<>(seqs);
    assertThat(distinct).hasSize(40);
    for (int i = 0; i < 40; i++) {
      assertThat(seqs.get(i)).isEqualTo(String.valueOf(i + 1));
    }
    assertSealedCorrectly();
  }

  @Test
  void anIntactChainVerifiesWithItsHead() {
    String a = balance();
    transfer("@World", a, "7");
    transfer("@World", a, "8");
    as(() -> chain.seal(FUTURE, 1000));

    ChainReport report = as(() -> chain.verify());

    assertThat(report.verified()).isTrue();
    assertThat(report.tenantId()).isEqualTo(tenant);
    assertThat(report.lastSeq()).isEqualTo(2);
    assertThat(report.headHash())
        .isEqualTo(
            rows("SELECT head_hash FROM ledger.chain_state WHERE tenant_id = ?", tenant)
                .getFirst());
    assertThat(report.brokenSeq()).isNull();
  }

  @Test
  void anEmptyChainVerifies() {
    ChainReport report = as(() -> chain.verify());
    assertThat(report.verified()).isTrue();
    assertThat(report.lastSeq()).isZero();
    assertThat(report.headHash()).isEqualTo(ChainHash.GENESIS);
  }

  // 10 §5: a row tampered with through the admin DB role is reported, exactly that row.
  @Test
  void aStoredHashTamperedThroughTheAdminRoleIsReportedAtThatRow() throws SQLException {
    List<Transaction> rows = sealedRows(4);
    Transaction victim = rows.get(2);
    try (Connection c =
            DriverManager.getConnection(
                LedgerContainers.jdbcUrl(),
                LedgerContainers.ADMIN_USER,
                LedgerContainers.ADMIN_PASSWORD);
        PreparedStatement ps =
            c.prepareStatement(
                "UPDATE ledger.transactions SET chain_hash = repeat('f', 64)"
                    + " WHERE transaction_id = ?")) {
      ps.setString(1, victim.transactionId());
      assertThat(ps.executeUpdate()).isOne();
    }

    ChainReport report = as(() -> chain.verify());

    assertThat(report.verified()).isFalse();
    assertThat(report.tenantId()).isEqualTo(tenant);
    assertThat(report.brokenSeq()).isEqualTo(3);
    assertThat(report.brokenTransactionId()).isEqualTo(victim.transactionId());
    assertThat(report.reason()).contains("chain_hash");
  }

  // A column change that bypasses the immutability trigger is still caught by the chain.
  @Test
  void anAmountChangedBehindTheTriggersBackIsReportedAtThatRow() throws SQLException {
    List<Transaction> rows = sealedRows(3);
    Transaction victim = rows.get(1);
    try (Connection c = LedgerContainers.superuserConnection()) {
      c.setAutoCommit(false);
      try (Statement s = c.createStatement()) {
        s.execute("SET LOCAL session_replication_role = replica");
      }
      try (PreparedStatement ps =
          c.prepareStatement(
              "UPDATE ledger.transactions SET precise_amount = precise_amount + 1"
                  + " WHERE transaction_id = ?")) {
        ps.setString(1, victim.transactionId());
        ps.executeUpdate();
      }
      c.commit();
    }

    ChainReport report = as(() -> chain.verify());

    assertThat(report.verified()).isFalse();
    assertThat(report.brokenSeq()).isEqualTo(2);
    assertThat(report.brokenTransactionId()).isEqualTo(victim.transactionId());
  }

  @Test
  void verifyingAllTenantsReportsEachAndOneTenantOnRequest() {
    sealedRows(1);
    String first = tenant;
    tenant = newTenant();
    sealedRows(2);

    List<ChainReport> all = verifier.verify(null);
    assertThat(all).extracting(ChainReport::tenantId).contains(first, tenant);

    assertThat(verifier.verify(tenant))
        .singleElement()
        .satisfies(r -> {
          assertThat(r.tenantId()).isEqualTo(tenant);
          assertThat(r.lastSeq()).isEqualTo(2);
          assertThat(r.verified()).isTrue();
        });
  }

  // 10 §6: chain_state is under RLS; a tenant sees only its own row.
  @Test
  void chainStateIsTenantIsolated() throws SQLException {
    String other = newTenant();
    assertThat(appCount(other, tenant)).isZero();
    assertThat(appCount(tenant, tenant)).isOne();
    assertThat(
            rows(
                "SELECT relrowsecurity || ',' || relforcerowsecurity FROM pg_class"
                    + " WHERE oid = 'ledger.chain_state'::regclass"))
        .containsExactly("true,true");
  }

  // V32.1 replaces V8.1's cross-tenant unique chain_seq index with a per-tenant one.
  @Test
  void chainSequencesAreUniquePerTenantOnly() {
    assertThat(
            rows(
                "SELECT indexdef FROM pg_indexes WHERE schemaname = 'ledger'"
                    + " AND indexdef ILIKE '%chain_seq)%' AND indexdef ILIKE '%UNIQUE%'"))
        .singleElement()
        .asString()
        .contains("(tenant_id, chain_seq)");
  }

  private List<Transaction> sealedRows(int n) {
    String a = balance();
    List<Transaction> rows = new ArrayList<>();
    for (int i = 0; i < n; i++) {
      rows.add(transfer("@World", a, String.valueOf(i + 1)));
    }
    assertThat(as(() -> chain.seal(FUTURE, 1000))).isEqualTo(n);
    return rows;
  }

  /**
   * Every sealed row of the tenant recomputes from its stored previous hash (Jblink assertSealed).
   */
  private void assertSealedCorrectly() {
    ChainReport report = as(() -> chain.verify());
    assertThat(report.verified()).as(String.valueOf(report.reason())).isTrue();
  }

  private String newTenant() {
    String id = tenants.create(NewTenant.named("chain", null)).tenant().tenantId();
    ledger =
        TenantContext.callAs(id, () -> ledgers.create(new NewLedger("chain", Map.of()))).ledgerId();
    return id;
  }

  private Transaction transfer(String source, String destination, String amount) {
    return as(() ->
        transactions.record(
            new NewTransaction(
                new BigDecimal(amount),
                null,
                100,
                "ref_" + UUID.randomUUID(),
                "chain",
                "USD",
                source,
                destination,
                true,
                BigDecimal.ZERO,
                false,
                false,
                true,
                null,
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

  private <T> T as(Supplier<T> work) {
    return TenantContext.callAs(tenant, work::get);
  }

  private static int appCount(String boundTenant, String rowTenant) throws SQLException {
    try (Connection c =
        DriverManager.getConnection(
            LedgerContainers.jdbcUrl(), LedgerContainers.APP_USER, LedgerContainers.APP_PASSWORD)) {
      c.setAutoCommit(false);
      try (PreparedStatement bind =
          c.prepareStatement("SELECT set_config('app.tenant_id', ?, true)")) {
        bind.setString(1, boundTenant);
        bind.execute();
      }
      try (PreparedStatement ps =
          c.prepareStatement("SELECT count(*) FROM ledger.chain_state WHERE tenant_id = ?")) {
        ps.setString(1, rowTenant);
        try (ResultSet rs = ps.executeQuery()) {
          rs.next();
          return rs.getInt(1);
        }
      } finally {
        c.rollback();
      }
    }
  }

  private static void superuser(String sql, String arg) throws SQLException {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps = c.prepareStatement(sql)) {
      ps.setString(1, arg);
      ps.executeUpdate();
    }
  }

  private static List<String> rows(String sql, String... args) {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps = c.prepareStatement(sql)) {
      for (int i = 0; i < args.length; i++) {
        ps.setString(i + 1, args[i]);
      }
      try (ResultSet rs = ps.executeQuery()) {
        List<String> rows = new ArrayList<>();
        while (rs.next()) {
          rows.add(rs.getString(1));
        }
        return rows;
      }
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }
}
