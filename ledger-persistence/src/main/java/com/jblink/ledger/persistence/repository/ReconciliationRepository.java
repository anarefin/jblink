package com.jblink.ledger.persistence.repository;

import com.jblink.ledger.persistence.entity.ReconMatchRow;
import com.jblink.ledger.persistence.entity.ReconciliationRow;
import jakarta.persistence.EntityManager;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.hibernate.Session;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Repository;

/**
 * Reconciliation runs, their progress and results (02 §2.13, V36.1, 08 §5.4) of the bound tenant, a
 * port of Jblink {@code database/reconciliation.go} ({@code RecordReconciliation}, {@code
 * GetReconciliation}, {@code UpdateReconciliationStatus}, {@code RecordMatches}, {@code
 * RecordUnmatched}, {@code SaveReconciliationProgress}, {@code LoadReconciliationProgress}). Every
 * statement runs on the caller's transaction connection, under RLS.
 */
@Repository
public class ReconciliationRepository {

  private static final String COLUMNS =
      "reconciliation_id, upload_id, status, matched_transactions, unmatched_transactions,"
          + " is_dry_run, started_at, completed_at, strategy, grouping_criteria,"
          + " matching_rules::text";

  /** The stored progress of a run. */
  public record Progress(long processedCount, @Nullable String lastProcessed) {}

  private final EntityManager entityManager;

  public ReconciliationRepository(EntityManager entityManager) {
    this.entityManager = entityManager;
  }

  /** Inserts a run with status {@code started}; {@code started_at} is the transaction time. */
  public ReconciliationRow insert(
      String reconciliationId,
      String uploadId,
      boolean dryRun,
      String strategy,
      @Nullable String groupingCriteria,
      String matchingRulesJson) {
    return work(c -> {
      try (PreparedStatement ps =
          c.prepareStatement(
              "INSERT INTO ledger.reconciliations (reconciliation_id, upload_id, status,"
                  + " is_dry_run, started_at, strategy, grouping_criteria, matching_rules)"
                  + " VALUES (?, ?, 'started', ?, now(), ?, ?, CAST(? AS jsonb)) RETURNING "
                  + COLUMNS)) {
        ps.setString(1, reconciliationId);
        ps.setString(2, uploadId);
        ps.setBoolean(3, dryRun);
        ps.setString(4, strategy);
        ps.setString(5, groupingCriteria);
        ps.setString(6, matchingRulesJson);
        try (ResultSet rs = ps.executeQuery()) {
          rs.next();
          return row(rs);
        }
      }
    });
  }

  /** The run, or empty when the tenant has none with that id. */
  public Optional<ReconciliationRow> find(String reconciliationId) {
    return work(c -> {
      try (PreparedStatement ps =
          c.prepareStatement(
              "SELECT " + COLUMNS + " FROM ledger.reconciliations WHERE reconciliation_id = ?")) {
        ps.setString(1, reconciliationId);
        try (ResultSet rs = ps.executeQuery()) {
          return rs.next() ? Optional.of(row(rs)) : Optional.<ReconciliationRow>empty();
        }
      }
    });
  }

  /**
   * Moves a {@code started} or {@code in_progress} run to {@code in_progress}, locking its row for
   * the caller's transaction; empty when the run is unknown or already finished.
   */
  public Optional<ReconciliationRow> markInProgress(String reconciliationId) {
    return work(c -> {
      try (PreparedStatement ps =
          c.prepareStatement(
              "UPDATE ledger.reconciliations SET status = 'in_progress'"
                  + " WHERE reconciliation_id = ? AND status IN ('started', 'in_progress')"
                  + " RETURNING "
                  + COLUMNS)) {
        ps.setString(1, reconciliationId);
        try (ResultSet rs = ps.executeQuery()) {
          return rs.next() ? Optional.of(row(rs)) : Optional.<ReconciliationRow>empty();
        }
      }
    });
  }

  /**
   * Completes an {@code in_progress} run: the counts are the recorded match and miss rows, and
   * {@code completed_at} is now. Returns the number of rows updated (0 or 1).
   */
  public int complete(String reconciliationId) {
    return update(
        "UPDATE ledger.reconciliations r SET status = 'completed', completed_at = now(),"
            + " matched_transactions = (SELECT count(*) FROM ledger.matches m"
            + "   WHERE m.reconciliation_id = r.reconciliation_id),"
            + " unmatched_transactions = (SELECT count(*) FROM ledger.unmatched u"
            + "   WHERE u.reconciliation_id = r.reconciliation_id)"
            + " WHERE reconciliation_id = ? AND status = 'in_progress'",
        reconciliationId);
  }

  /** Marks an unfinished run {@code failed}; returns the number of rows updated (0 or 1). */
  public int fail(String reconciliationId) {
    return update(
        "UPDATE ledger.reconciliations SET status = 'failed'"
            + " WHERE reconciliation_id = ? AND status IN ('started', 'in_progress')",
        reconciliationId);
  }

  /** A page of the tenant's runs, oldest first ({@code started_at}, then id), for a reindex. */
  public List<ReconciliationRow> page(int limit, int offset) {
    return work(c -> {
      try (PreparedStatement ps =
          c.prepareStatement(
              "SELECT "
                  + COLUMNS
                  + " FROM ledger.reconciliations ORDER BY started_at, reconciliation_id"
                  + " LIMIT ? OFFSET ?")) {
        ps.setInt(1, limit);
        ps.setInt(2, offset);
        try (ResultSet rs = ps.executeQuery()) {
          List<ReconciliationRow> rows = new ArrayList<>();
          while (rs.next()) {
            rows.add(row(rs));
          }
          return rows;
        }
      }
    });
  }

  /** How many runs the tenant has. */
  public long count() {
    return work(c -> {
      try (PreparedStatement ps =
              c.prepareStatement("SELECT count(*) FROM ledger.reconciliations");
          ResultSet rs = ps.executeQuery()) {
        rs.next();
        return rs.getLong(1);
      }
    });
  }

  /** The run's checkpoint; zero progress when none is stored yet. */
  public Progress progress(String reconciliationId) {
    return work(c -> {
      try (PreparedStatement ps =
          c.prepareStatement(
              "SELECT processed_count, last_processed_external_txn_id"
                  + " FROM ledger.reconciliation_progress WHERE reconciliation_id = ?")) {
        ps.setString(1, reconciliationId);
        try (ResultSet rs = ps.executeQuery()) {
          return rs.next() ? new Progress(rs.getLong(1), rs.getString(2)) : new Progress(0, null);
        }
      }
    });
  }

  /** Stores the run's checkpoint (insert or replace). */
  public void saveProgress(String reconciliationId, long processedCount, String lastProcessed) {
    work(c -> {
      try (PreparedStatement ps =
          c.prepareStatement(
              "INSERT INTO ledger.reconciliation_progress"
                  + " (reconciliation_id, processed_count, last_processed_external_txn_id)"
                  + " VALUES (?, ?, ?) ON CONFLICT (reconciliation_id) DO UPDATE SET"
                  + " processed_count = EXCLUDED.processed_count,"
                  + " last_processed_external_txn_id = EXCLUDED.last_processed_external_txn_id")) {
        ps.setString(1, reconciliationId);
        ps.setLong(2, processedCount);
        ps.setString(3, lastProcessed);
        return ps.executeUpdate();
      }
    });
  }

  /** Records matches of the run as one JDBC batch. */
  public void insertMatches(String reconciliationId, List<ReconMatchRow> matches) {
    if (matches.isEmpty()) {
      return;
    }
    work(c -> {
      try (PreparedStatement ps =
          c.prepareStatement(
              "INSERT INTO ledger.matches (external_transaction_id, internal_transaction_id,"
                  + " reconciliation_id, amount, date) VALUES (?, ?, ?, ?, ?)")) {
        for (ReconMatchRow m : matches) {
          ps.setString(1, m.externalTransactionId());
          ps.setString(2, m.internalTransactionId());
          ps.setString(3, reconciliationId);
          ps.setBigDecimal(4, m.amount());
          ps.setObject(5, utc(m.date()));
          ps.addBatch();
        }
        return ps.executeBatch();
      }
    });
  }

  /** Records misses of the run (external transaction id and date) as one JDBC batch. */
  public void insertUnmatched(String reconciliationId, List<Unmatched> unmatched) {
    if (unmatched.isEmpty()) {
      return;
    }
    work(c -> {
      try (PreparedStatement ps =
          c.prepareStatement(
              "INSERT INTO ledger.unmatched (external_transaction_id, reconciliation_id, date)"
                  + " VALUES (?, ?, ?)")) {
        for (Unmatched u : unmatched) {
          ps.setString(1, u.externalTransactionId());
          ps.setString(2, reconciliationId);
          ps.setObject(3, utc(u.date()));
          ps.addBatch();
        }
        return ps.executeBatch();
      }
    });
  }

  /** A miss to record. */
  public record Unmatched(String externalTransactionId, Instant date) {}

  /** The run's matches in insertion order. */
  public List<ReconMatchRow> matches(String reconciliationId) {
    return work(c -> {
      try (PreparedStatement ps =
          c.prepareStatement(
              "SELECT external_transaction_id, internal_transaction_id, amount, date"
                  + " FROM ledger.matches WHERE reconciliation_id = ? ORDER BY id")) {
        ps.setString(1, reconciliationId);
        try (ResultSet rs = ps.executeQuery()) {
          List<ReconMatchRow> out = new ArrayList<>();
          while (rs.next()) {
            out.add(
                new ReconMatchRow(
                    rs.getString(1),
                    rs.getString(2),
                    rs.getBigDecimal(3),
                    rs.getObject(4, OffsetDateTime.class).toInstant()));
          }
          return out;
        }
      }
    });
  }

  private int update(String sql, String id) {
    return work(c -> {
      try (PreparedStatement ps = c.prepareStatement(sql)) {
        ps.setString(1, id);
        return ps.executeUpdate();
      }
    });
  }

  private <T> T work(Work<T> work) {
    return entityManager.unwrap(Session.class).doReturningWork(work::apply);
  }

  @FunctionalInterface
  interface Work<T> {
    T apply(Connection connection) throws SQLException;
  }

  static OffsetDateTime utc(Instant instant) {
    return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
  }

  private static @Nullable Instant instant(ResultSet rs, int column) throws SQLException {
    OffsetDateTime t = rs.getObject(column, OffsetDateTime.class);
    return t == null ? null : t.toInstant();
  }

  private static ReconciliationRow row(ResultSet rs) throws SQLException {
    return new ReconciliationRow(
        rs.getString(1),
        rs.getString(2),
        rs.getString(3),
        rs.getInt(4),
        rs.getInt(5),
        rs.getBoolean(6),
        instant(rs, 7),
        instant(rs, 8),
        rs.getString(9),
        rs.getString(10),
        rs.getString(11));
  }
}
