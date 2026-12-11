package com.jblink.ledger.persistence.repository;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Repository;

/**
 * The CDC replication slot's state (jledger 18, D-118.2) from {@code pg_replication_slots}, which
 * every role may read: whether a consumer (Debezium) is connected, and how many bytes of WAL the
 * slot holds that the consumer has not confirmed. Reads no tenant table.
 */
@Repository
@TouchesNoTenantTable
public class CdcSlotRepository {

  /** A slot's state; {@code lagBytes} is the WAL between now and its confirmed position. */
  public record Slot(boolean active, long lagBytes) {}

  private static final Logger log = LoggerFactory.getLogger(CdcSlotRepository.class);

  // A logical slot confirms confirmed_flush_lsn; a physical one has only restart_lsn.
  private static final String SQL =
      "SELECT active, CAST(pg_wal_lsn_diff(pg_current_wal_lsn(),"
          + " COALESCE(confirmed_flush_lsn, restart_lsn)) AS bigint)"
          + " FROM pg_replication_slots WHERE slot_name = ?";

  private final DataSource dataSource;

  public CdcSlotRepository(DataSource dataSource) {
    this.dataSource = dataSource;
  }

  /** The slot named {@code slotName}; empty when it does not exist or cannot be read. */
  public Optional<Slot> find(String slotName) {
    try (Connection c = dataSource.getConnection();
        PreparedStatement ps = c.prepareStatement(SQL)) {
      ps.setString(1, slotName);
      try (ResultSet rs = ps.executeQuery()) {
        if (!rs.next()) {
          return Optional.empty();
        }
        boolean active = rs.getBoolean(1);
        long lag = rs.getLong(2);
        return Optional.of(new Slot(active, Math.max(0, lag)));
      }
    } catch (SQLException e) {
      // Only the SQL state and class: driver messages can echo connection details.
      log.warn(
          "CDC slot read failed: {} (SQLState {})", e.getClass().getSimpleName(), e.getSQLState());
      return Optional.empty();
    }
  }
}
