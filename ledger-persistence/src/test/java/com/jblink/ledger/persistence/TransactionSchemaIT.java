package com.jblink.ledger.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.persistence.entity.BalanceEntity;
import com.jblink.ledger.persistence.entity.TransactionEntity;
import com.jblink.ledger.persistence.repository.BalanceRepository;
import com.jblink.ledger.persistence.repository.BalanceWriteRepository;
import com.jblink.ledger.persistence.repository.TransactionRepository;
import com.jblink.ledger.testsupport.LedgerContainers;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Ticket 08 schema (02 §2.7, §2.8; TXN-1, TXN-2, TXN-4, BAL-4; 10 §4, §6): transaction rows are
 * immutable except {@code meta_data} and the chain columns, can never be deleted, are journaled on
 * every insert and update, have tenant-scoped unique references, and are isolated by RLS. Balance
 * amounts are written only by the version-checked update.
 */
@SpringBootTest(
    classes = PersistenceTestApplication.class,
    properties = "spring.flyway.enabled=false")
@Import(com.jblink.ledger.testsupport.LedgerContainersConfiguration.class)
class TransactionSchemaIT {

  @Autowired TransactionRepository transactions;
  @Autowired BalanceRepository balances;
  @Autowired BalanceWriteRepository balanceWrites;
  @Autowired TransactionTemplate tx;

  String tenantA;
  String tenantB;
  String srcA;
  String dstA;
  String srcB;
  String dstB;

  @BeforeEach
  void seed() throws SQLException {
    tenantA = "tnt_" + UUID.randomUUID();
    tenantB = "tnt_" + UUID.randomUUID();
    String ledgerA = "ldg_" + UUID.randomUUID();
    String ledgerB = "ldg_" + UUID.randomUUID();
    sql("INSERT INTO ledger.tenants (tenant_id, name) VALUES (?, 'A'), (?, 'B')", tenantA, tenantB);
    sql(
        "INSERT INTO ledger.ledgers (tenant_id, ledger_id, name) VALUES (?, ?, 'a'), (?, ?, 'b')",
        tenantA,
        ledgerA,
        tenantB,
        ledgerB);
    srcA = balance(tenantA, ledgerA);
    dstA = balance(tenantA, ledgerA);
    srcB = balance(tenantB, ledgerB);
    dstB = balance(tenantB, ledgerB);
  }

  @Test
  void aTransactionRowIsStoredExactlyAndJournaled() {
    TransactionEntity saved = inTenant(tenantA, () -> transactions.saveAndFlush(row(srcA, dstA)));

    assertThat(saved.getTenantId()).isEqualTo(tenantA);
    TransactionEntity reread =
        inTenant(
            tenantA,
            () -> transactions.findByTransactionId(saved.getTransactionId()).orElseThrow());
    assertThat(reread.getPreciseAmount()).isEqualTo(new BigInteger("1" + "0".repeat(40)));
    assertThat(reread.getAmount()).isEqualByComparingTo("100.5");
    assertThat(reread.getStatus()).isEqualTo(TransactionStatus.APPLIED);
    assertThat(reread.getMetaData()).containsEntry("k", "v");

    assertThat(
            query(
                "SELECT tenant_id || ',' || action_type || ',' || (old_data IS NULL)::text || ','"
                    + " || (new_data->>'reference') FROM ledger.transaction_journal"
                    + " WHERE transaction_id = ?",
                saved.getTransactionId()))
        .containsExactly(tenantA + ",INSERT,true," + saved.getReference());
  }

  // TXN-1: only meta_data and the chain columns may change; every update is journaled.
  @Test
  void onlyMetaDataAndTheChainColumnsMayChange() throws SQLException {
    String id =
        inTenant(tenantA, () -> transactions.saveAndFlush(row(srcA, dstA))).getTransactionId();

    sql(
        "UPDATE ledger.transactions SET meta_data = '{\"x\": 1}', chain_seq = 1,"
            + " chain_prev_hash = repeat('0', 64), chain_hash = repeat('a', 64)"
            + " WHERE transaction_id = ?",
        id);
    assertThat(
            query(
                "SELECT concat_ws(',', action_type, coalesce(old_data->>'meta_data', '-'),"
                    + " coalesce(new_data->'meta_data'->>'x', '-'))"
                    + " FROM ledger.transaction_journal WHERE transaction_id = ? ORDER BY id",
                id))
        .containsExactly("INSERT,-,-", "UPDATE,{\"k\": \"v\"},1");

    for (String set :
        List.of(
            "status = 'VOID'",
            "precise_amount = 1",
            "amount = 1",
            "reference = 'other'",
            "source = NULL",
            "currency = 'EUR'",
            "description = 'x'",
            "hash = 'x'",
            "effective_date = now()",
            "parent_transaction = 'p'",
            "allow_overdraft = true",
            "request_fingerprint = '\\x00'")) {
      assertThatThrownBy(
              () -> sql("UPDATE ledger.transactions SET " + set + " WHERE transaction_id = ?", id))
          .as(set)
          .hasMessageContaining("only meta_data and the chain columns");
    }
    // Even the superuser cannot delete a transaction.
    assertThatThrownBy(() -> sql("DELETE FROM ledger.transactions WHERE transaction_id = ?", id))
        .hasMessageContaining("cannot be deleted");
  }

  // TXN-4, D-10: the reference is unique per tenant.
  @Test
  void theReferenceIsUniquePerTenant() {
    String reference = "ref_" + UUID.randomUUID();
    inTenant(tenantA, () -> transactions.saveAndFlush(row(srcA, dstA, reference)));

    assertThatThrownBy(
            () -> inTenant(tenantA, () -> transactions.saveAndFlush(row(dstA, srcA, reference))))
        .hasMessageContaining("uq_txn_reference");
    inTenant(tenantB, () -> transactions.saveAndFlush(row(srcB, dstB, reference)));
    assertThat(inTenant(tenantA, () -> transactions.existsByReference(reference))).isTrue();
    assertThat(inTenant(tenantA, () -> transactions.existsByReference("ref_missing"))).isFalse();
  }

  // TXN-2.
  @Test
  void sourceAndDestinationDiffer() {
    assertThatThrownBy(() -> inTenant(tenantA, () -> transactions.saveAndFlush(row(srcA, srcA))))
        .hasMessageContaining("src_ne_dst");
  }

  // BAL-4: a write with a stale version changes nothing; currency is never written.
  @Test
  void aBalanceWriteWithAStaleVersionAffectsNoRow() {
    int first =
        inTenant(
            tenantA,
            () -> {
              // V107.1: going below zero needs a declared floor (here: none).
              java.util.Map<String, BigInteger> floors = new java.util.HashMap<>();
              floors.put(srcA, null);
              balanceWrites.declareFloors(floors);
              return balanceWrites.updateAmounts(srcA, 1, n(0), n(250), n(0), n(10), 100L);
            });
    assertThat(first).isEqualTo(1);
    BalanceEntity after = inTenant(tenantA, () -> balances.findByBalanceId(srcA).orElseThrow());
    assertThat(after.getVersion()).isEqualTo(2);
    assertThat(after.getDebitBalance()).isEqualTo(n(250));
    assertThat(after.getBalance()).isEqualTo(n(-250));
    assertThat(after.getInflightBalance()).isEqualTo(n(-10));
    assertThat(after.getPrecision()).isEqualTo(100L);

    int stale =
        inTenant(
            tenantA, () -> balanceWrites.updateAmounts(srcA, 1, n(0), n(999), n(0), n(0), 100L));
    assertThat(stale).isZero();
    // Another tenant's balance is invisible to the write.
    assertThat(
            inTenant(
                tenantA, () -> balanceWrites.updateAmounts(srcB, 1, n(1), n(0), n(0), n(0), null)))
        .isZero();
  }

  // 10 §6: RLS on both new tables.
  @Test
  void tenantsCannotSeeEachOthersTransactionsOrJournal() {
    String b =
        inTenant(tenantB, () -> transactions.saveAndFlush(row(srcB, dstB))).getTransactionId();

    inTenant(
        tenantA,
        () -> {
          assertThat(transactions.findByTransactionId(b)).isEmpty();
          assertThat(transactions.count()).isZero();
          return null;
        });
    assertThat(inTenant(tenantB, () -> transactions.findByTransactionId(b))).isPresent();
    for (String table : List.of("transactions", "transaction_journal")) {
      assertThat(
              query(
                  "SELECT relrowsecurity || ',' || relforcerowsecurity FROM pg_class"
                      + " WHERE oid = ?::regclass",
                  "ledger." + table))
          .containsExactly("true,true");
    }
    assertThat(appCount(tenantA, "ledger.transaction_journal", b)).isZero();
    assertThat(appCount(tenantB, "ledger.transaction_journal", b)).isEqualTo(1);
  }

  private long appCount(String tenant, String table, String transactionId) {
    try (Connection c =
            java.sql.DriverManager.getConnection(
                LedgerContainers.jdbcUrl(),
                LedgerContainers.APP_USER,
                LedgerContainers.APP_PASSWORD);
        PreparedStatement bind =
            c.prepareStatement("SELECT set_config('app.tenant_id', ?, false)");
        PreparedStatement ps =
            c.prepareStatement("SELECT count(*) FROM " + table + " WHERE transaction_id = ?")) {
      bind.setString(1, tenant);
      bind.execute();
      ps.setString(1, transactionId);
      try (ResultSet rs = ps.executeQuery()) {
        rs.next();
        return rs.getLong(1);
      }
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  private String balance(String tenant, String ledgerId) {
    return inTenant(
            tenant,
            () ->
                balances.saveAndFlush(
                    new BalanceEntity("bln_" + UUID.randomUUID(), ledgerId, "USD")))
        .getBalanceId();
  }

  private TransactionEntity row(String source, String destination) {
    return row(source, destination, "ref_" + UUID.randomUUID());
  }

  private TransactionEntity row(String source, String destination, String reference) {
    Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
    TransactionEntity e =
        new TransactionEntity(
            "txn_" + UUID.randomUUID(),
            reference,
            new BigDecimal("100.5"),
            new BigInteger("1" + "0".repeat(40)),
            100,
            "USD",
            TransactionStatus.APPLIED,
            now,
            now);
    e.setSource(source);
    e.setDestination(destination);
    e.setDescription("test");
    e.setHash("h");
    e.setMetaData(Map.of("k", "v"));
    return e;
  }

  private static BigInteger n(long v) {
    return BigInteger.valueOf(v);
  }

  private <T> T inTenant(String tenant, Supplier<T> work) {
    return TenantContext.callAs(tenant, () -> tx.execute(s -> work.get()));
  }

  private static void sql(String sql, String... args) throws SQLException {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps = c.prepareStatement(sql)) {
      for (int i = 0; i < args.length; i++) {
        ps.setString(i + 1, args[i]);
      }
      ps.executeUpdate();
    }
  }

  private static List<String> query(String sql, String... args) {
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
