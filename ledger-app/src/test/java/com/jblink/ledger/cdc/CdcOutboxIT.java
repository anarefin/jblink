package com.jblink.ledger.cdc;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;

/**
 * Jledger 13 (D-113.1): every {@code ledger_events} row reaches Kafka topic {@code jblink.events}
 * through Debezium's Outbox Event Router, with no write by the app. Rows written before Debezium's
 * first start arrive through its initial snapshot, later ones through the replication slot; the
 * partitioned table is published via its root.
 */
@Tag("cdc")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class CdcOutboxIT extends CdcItSupport {

  @Test
  void everyLedgerEventReachesKafkaAndADedupingConsumerProcessesEachOnce() throws Exception {
    newLedger();
    List<String> before = new ArrayList<>();
    for (int i = 0; i < 3; i++) {
      before.add(pay());
    }
    // Events reach ledger_events, the table Debezium reads, only when they get their seq (ADR
    // 0006). No worker runs here, so this read does it: without it the snapshot would be empty.
    assertThat(feed()).hasSize(3 + 3);
    stack.startDebezium(); // the snapshot carries the events written so far
    // A new partition can lose its first batch with more than one (docs/cdc.md).
    assertThat(stack.debezium.getLogs()).contains("max.in.flight.requests.per.connection = 1\n");
    for (int i = 0; i < 5; i++) {
      pay();
    }
    List<FeedEvent> feed = feed();
    assertThat(feed).hasSize(3 + 8); // ledger.created, 2 x balance.created, 8 payments
    assertGapFree(feed);

    try (DedupingEventConsumer consumer = new DedupingEventConsumer(stack.bootstrapServers())) {
      awaitAll(consumer, feed, Duration.ofMinutes(2));
      // Drain a little longer so a late duplicate would be seen too.
      for (int i = 0; i < 4; i++) {
        consumer.poll();
      }

      assertThat(consumer.processed().keySet())
          .containsExactlyInAnyOrderElementsOf(feed.stream().map(FeedEvent::eventId).toList());
      // Keyed by event_id over several partitions: the seq header restores the feed's order.
      assertThat(consumer.processedSeqs())
          .containsExactlyInAnyOrderElementsOf(feed.stream().map(FeedEvent::seq).toList());
      for (FeedEvent e : feed) {
        assertThat(consumer.processed().get(e.eventId()).seq()).isEqualTo(e.seq());
      }
      DedupingEventConsumer.Processed first = consumer.processed().get(feed.get(3).eventId());
      assertThat(first.type()).isEqualTo("transaction.applied");
      // The value is the stored payload, as GET /events returns it.
      assertThat(first.value())
          .contains("\"event\":\"transaction.applied\"")
          .contains("\"transaction_id\":\"" + before.getFirst() + "\"");
    }
  }

  @Test
  void theMigrationPublishesOnlyLedgerEventsViaThePartitionRoot() throws Exception {
    try (Connection c = DriverManager.getConnection(stack.jdbcUrl(), "postgres", "postgres");
        Statement s = c.createStatement()) {
      ResultSet p =
          s.executeQuery(
              "SELECT pubviaroot, pubinsert, pubupdate, pubdelete, pubtruncate FROM pg_publication"
                  + " WHERE pubname = 'jblink_cdc_events'");
      assertThat(p.next()).isTrue();
      assertThat(p.getBoolean(1)).isTrue();
      assertThat(p.getBoolean(2)).isTrue();
      assertThat(p.getBoolean(3) || p.getBoolean(4) || p.getBoolean(5)).isFalse();
      ResultSet t =
          s.executeQuery(
              "SELECT schemaname || '.' || tablename FROM pg_publication_tables"
                  + " WHERE pubname = 'jblink_cdc_events'");
      List<String> tables = new ArrayList<>();
      while (t.next()) {
        tables.add(t.getString(1));
      }
      assertThat(tables).containsExactly("ledger.ledger_events");
      ResultSet r =
          s.executeQuery(
              "SELECT rolreplication, rolcanlogin, rolsuper FROM pg_roles"
                  + " WHERE rolname = 'jblink_cdc'");
      assertThat(r.next()).isTrue();
      assertThat(r.getBoolean(1)).isTrue();
      assertThat(r.getBoolean(2)).isTrue();
      assertThat(r.getBoolean(3)).isFalse();
      ResultSet w = s.executeQuery("SHOW wal_level");
      w.next();
      assertThat(w.getString(1)).isEqualTo("logical");
    }
  }
}
