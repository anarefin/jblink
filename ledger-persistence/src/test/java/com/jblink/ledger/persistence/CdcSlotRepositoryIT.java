package com.jblink.ledger.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.persistence.repository.CdcSlotRepository;
import com.jblink.ledger.testsupport.LedgerContainers;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

/**
 * Jledger 18 (D-118.2): the app role reads the CDC replication slot's state for the {@code
 * ledger.cdc.slot.*} gauges, outside any tenant transaction. The test container has no logical
 * decoding, so a physical slot stands in for Debezium's: same view, same lag arithmetic.
 */
@SpringBootTest(
    classes = PersistenceTestApplication.class,
    properties = "spring.flyway.enabled=false")
@Import(com.jblink.ledger.testsupport.LedgerContainersConfiguration.class)
class CdcSlotRepositoryIT {

  @Autowired CdcSlotRepository slots;

  @Test
  void aMissingSlotReadsAsAbsent() {
    assertThat(slots.find("no_such_slot_" + UUID.randomUUID().toString().replace('-', '_')))
        .isEmpty();
  }

  @Test
  void anUnconsumedSlotReadsAsInactiveWithTheWalItHolds() throws SQLException {
    String slot = "cdc_it_" + UUID.randomUUID().toString().replace('-', '_');
    superuser("SELECT pg_create_physical_replication_slot('" + slot + "', true)");
    try {
      // Logged writes after the slot reserved its position: WAL the slot holds.
      superuser(
          "CREATE TABLE public." + slot + "_fill AS SELECT g FROM generate_series(1, 20000) g");
      superuser("DROP TABLE public." + slot + "_fill");

      CdcSlotRepository.Slot read = slots.find(slot).orElseThrow();

      assertThat(read.active()).isFalse();
      assertThat(read.lagBytes()).isPositive();
    } finally {
      superuser("SELECT pg_drop_replication_slot('" + slot + "')");
    }
  }

  private static void superuser(String sql) throws SQLException {
    try (Connection c = LedgerContainers.superuserConnection();
        Statement s = c.createStatement()) {
      s.execute(sql);
    }
  }
}
