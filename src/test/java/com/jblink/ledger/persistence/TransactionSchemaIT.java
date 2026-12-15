package com.jblink.ledger.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.persistence.entity.BalanceEntity;
import com.jblink.ledger.persistence.entity.TransactionEntity;
import com.jblink.ledger.persistence.repository.BalanceRepository;
import com.jblink.ledger.persistence.repository.BalanceWriteRepository;
import com.jblink.ledger.persistence.repository.TransactionRepository;
import com.jblink.ledger.testsupport.IsolatedDatabase;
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
 * every insert and update, and have unique references. Balance amounts are written only by the
 * version-checked update.
 *
 * <p>It runs in a database of its own: one test seals a row with chain columns written by hand,
 * which would break the shared ledger hash chain the service tests seal and verify.
 */
@SpringBootTest(
    classes = PersistenceTestApplication.class,
    properties = "spring.flyway.enabled=false")
@Import(IsolatedDatabase.class)
class TransactionSchemaIT {

  @Autowired TransactionRepository transactions;
  @Autowired BalanceRepository balances;
  @Autowired BalanceWriteRepository balanceWrites;
  @Autowired TransactionTemplate tx;

  String srcA;
  String dstA;
  String srcB;
  String dstB;

  @BeforeEach
  void seed() throws SQLException {
    String ledgerA = "ldg_" + UUID.randomUUID();
    String ledgerB = "ldg_" + UUID.randomUUID();
    sql("INSERT INTO ledger.ledgers (ledger_id, name) VALUES (?, 'a'), (?, 'b')", ledgerA, ledgerB);
    srcA = balance(ledgerA);
    dstA = balance(ledgerA);
    srcB = balance(ledgerB);
    dstB = balance(ledgerB);
  }

  @Test
  void aTransactionRowIsStoredExactlyAndJournaled() {
    TransactionEntity saved = inTx(() -> transactions.saveAndFlush(row(srcA, dstA)));

    TransactionEntity reread =
        inTx(() -> transactions.findByTransactionId(saved.getTransactionId()).orElseThrow());
    assertThat(reread.getPreciseAmount()).isEqualTo(new BigInteger("1" + "0".repeat(40)));
    assertThat(reread.getAmount()).isEqualByComparingTo("100.5");
    assertThat(reread.getStatus()).isEqualTo(TransactionStatus.APPLIED);
    assertThat(reread.getMetaData()).containsEntry("k", "v");

    assertThat(
            query(
                "SELECT action_type || ',' || (old_data IS NULL)::text || ','"
                    + " || (new_data->>'reference') FROM ledger.transaction_journal"
                    + " WHERE transaction_id = ?",
                saved.getTransactionId()))
        .containsExactly("INSERT,true," + saved.getReference());
  }

  // TXN-1: only meta_data and the chain columns may change; every update is journaled.
  @Test
  void onlyMetaDataAndTheChainColumnsMayChange() throws SQLException {
    String id = inTx(() -> transactions.saveAndFlush(row(srcA, dstA))).getTransactionId();

    sql(
        "UPDATE ledger.transactions SET meta_data = '{\"x\": 1}',"
            + " chain_seq = (SELECT COALESCE(max(chain_seq), 0) + 1 FROM ledger.transactions),"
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

  // TXN-4, D-10: the reference is unique.
  @Test
  void theReferenceIsUnique() {
    String reference = "ref_" + UUID.randomUUID();
    inTx(() -> transactions.saveAndFlush(row(srcA, dstA, reference)));

    assertThatThrownBy(() -> inTx(() -> transactions.saveAndFlush(row(dstA, srcA, reference))))
        .hasMessageContaining("uq_txn_reference");
    assertThatThrownBy(() -> inTx(() -> transactions.saveAndFlush(row(srcB, dstB, reference))))
        .hasMessageContaining("uq_txn_reference");
    assertThat(inTx(() -> transactions.existsByReference(reference))).isTrue();
    assertThat(inTx(() -> transactions.existsByReference("ref_missing"))).isFalse();
  }

  // TXN-2.
  @Test
  void sourceAndDestinationDiffer() {
    assertThatThrownBy(() -> inTx(() -> transactions.saveAndFlush(row(srcA, srcA))))
        .hasMessageContaining("src_ne_dst");
  }

  // BAL-4: a write with a stale version changes nothing; currency is never written.
  @Test
  void aBalanceWriteWithAStaleVersionAffectsNoRow() {
    int first =
        inTx(() -> {
          // V107.1: going below zero needs a declared floor (here: none).
          java.util.Map<String, BigInteger> floors = new java.util.HashMap<>();
          floors.put(srcA, null);
          balanceWrites.declareFloors(floors);
          return balanceWrites.updateAmounts(srcA, 1, n(0), n(250), n(0), n(10), 100L);
        });
    assertThat(first).isEqualTo(1);
    BalanceEntity after = inTx(() -> balances.findByBalanceId(srcA).orElseThrow());
    assertThat(after.getVersion()).isEqualTo(2);
    assertThat(after.getDebitBalance()).isEqualTo(n(250));
    assertThat(after.getBalance()).isEqualTo(n(-250));
    assertThat(after.getInflightBalance()).isEqualTo(n(-10));
    assertThat(after.getPrecision()).isEqualTo(100L);

    int stale = inTx(() -> balanceWrites.updateAmounts(srcA, 1, n(0), n(999), n(0), n(0), 100L));
    assertThat(stale).isZero();
    // A balance that does not exist is not written.
    assertThat(
            inTx(() -> balanceWrites.updateAmounts("bln_missing", 1, n(1), n(0), n(0), n(0), null)))
        .isZero();
  }

  private String balance(String ledgerId) {
    return inTx(() ->
            balances.saveAndFlush(new BalanceEntity("bln_" + UUID.randomUUID(), ledgerId, "USD")))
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

  private <T> T inTx(Supplier<T> work) {
    return tx.execute(s -> work.get());
  }

  private static void sql(String sql, String... args) throws SQLException {
    try (Connection c = IsolatedDatabase.superuserConnection();
        PreparedStatement ps = c.prepareStatement(sql)) {
      for (int i = 0; i < args.length; i++) {
        ps.setString(i + 1, args[i]);
      }
      ps.executeUpdate();
    }
  }

  private static List<String> query(String sql, String... args) {
    try (Connection c = IsolatedDatabase.superuserConnection();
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
