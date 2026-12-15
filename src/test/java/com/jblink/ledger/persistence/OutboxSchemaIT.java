package com.jblink.ledger.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.persistence.entity.OutboxEventRow;
import com.jblink.ledger.persistence.repository.OutboxEventRepository;
import com.jblink.ledger.persistence.repository.OutboxRelayRepository;
import com.jblink.ledger.testsupport.LedgerContainers;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Ticket 13 schema (02 §2.15): outbox events are written by {@code ledger_app} in the caller's
 * transaction, and the relay claims and releases them as {@code ledger_app} too, inside the
 * application's transactions. A dedup key is unique per type while undelivered.
 */
@SpringBootTest(
    classes = PersistenceTestApplication.class,
    properties = "spring.flyway.enabled=false")
@Import(com.jblink.ledger.testsupport.LedgerContainersConfiguration.class)
class OutboxSchemaIT {

  @Autowired OutboxEventRepository events;
  @Autowired OutboxRelayRepository relay;
  @Autowired TransactionTemplate tx;

  @Test
  void theRelayClaimsAndReleasesEventsInTheApplicationTransaction() {
    String key = "txn_" + UUID.randomUUID();
    long id = inTx(() -> insert(key));

    List<OutboxEventRow> claimed =
        inTx(() -> relay.claimDue(List.of("ENQUEUE"), 10_000, Duration.ofSeconds(30)));
    try {
      assertThat(claimed).anySatisfy(e -> assertThat(e.dedupKey()).isEqualTo(key));
      assertThat(query("SELECT status FROM ledger.outbox_events WHERE id = " + id))
          .containsExactly("processing");
    } finally {
      tx.executeWithoutResult(
          s -> relay.release(claimed.stream().map(OutboxEventRow::id).toList()));
    }
    assertThat(query("SELECT status FROM ledger.outbox_events WHERE id = " + id))
        .containsExactly("pending");

    // A rolled-back transaction rolls the relay's JDBC write back with it.
    tx.executeWithoutResult(s -> {
      relay.claimIds(List.of(id), List.of("ENQUEUE"), Duration.ofSeconds(30));
      s.setRollbackOnly();
    });
    assertThat(query("SELECT status FROM ledger.outbox_events WHERE id = " + id))
        .containsExactly("pending");
  }

  @Test
  void anUndeliveredDedupKeyIsUniquePerType() {
    String key = "txn_" + UUID.randomUUID();
    inTx(() -> insert(key));

    assertThatThrownBy(() -> inTx(() -> insert(key)))
        .hasMessageContaining("outbox_events_dedup_idx");
    // Another type may use the same key.
    assertThat(
            inTx(() -> events.insert("MONITOR_EVAL", "balance", "bln_x", key, Map.of("k", "v"), 5)))
        .isPositive();
  }

  private long insert(String key) {
    return events.insert("ENQUEUE", "balance", "bln_x", key, Map.of("k", "v"), 5);
  }

  private <T> T inTx(Supplier<T> work) {
    return tx.execute(s -> work.get());
  }

  private static List<String> query(String sql) {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps = c.prepareStatement(sql);
        ResultSet rs = ps.executeQuery()) {
      List<String> out = new java.util.ArrayList<>();
      while (rs.next()) {
        out.add(rs.getString(1));
      }
      return out;
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }
}
