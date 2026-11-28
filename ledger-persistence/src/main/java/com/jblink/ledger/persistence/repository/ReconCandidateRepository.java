package com.jblink.ledger.persistence.repository;

import com.jblink.ledger.persistence.entity.ReconGroupRow;
import com.jblink.ledger.persistence.entity.ReconTransactionRow;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.sql.Array;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import org.hibernate.Session;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Repository;

/**
 * What a reconciliation run reads (08 §5.3), a port of Jblink {@code
 * database/transaction_criteria.go} ({@code GetTransactionsByCriteria}), {@code
 * database/transaction_grouping.go} ({@code GroupTransactions}) and {@code
 * FetchAndGroupExternalTransactions}, under RLS on the caller's transaction connection.
 *
 * <p>Internal candidates are {@code APPLIED} transactions not yet matched in the same run. External
 * transactions are read in {@code COLLATE "C"} order of their id (or group key) after a cursor, so
 * a resumed run continues exactly after its checkpoint.
 *
 * <p>Grouping criteria are a fixed column list or {@code meta_data.<key>} (key bound as a
 * parameter), never free SQL.
 */
@Repository
public class ReconCandidateRepository {

  /** A validated grouping expression: SQL over alias {@code t} or {@code e}, with its parameter. */
  public record GroupKey(String sql, @Nullable String parameter) {}

  private static final Map<String, String> INTERNAL_GROUP_COLUMNS =
      Map.of(
          "transaction_id", "t.transaction_id",
          "parent_transaction", "t.parent_transaction",
          "source", "t.source",
          "destination", "t.destination",
          "reference", "t.reference",
          "currency", "t.currency",
          "description", "t.description",
          "status", "t.status",
          "created_at", "t.created_at::text",
          "effective_date", "t.effective_date::text");

  private static final Map<String, String> EXTERNAL_GROUP_COLUMNS =
      Map.of(
          "id", "e.id",
          "amount", "e.amount::text",
          "reference", "e.reference",
          "currency", "e.currency",
          "description", "e.description",
          "date", "e.date::text",
          "source", "e.source");

  private static final String META_PREFIX = "meta_data.";
  private static final Pattern META_KEY = Pattern.compile("[A-Za-z0-9_\\-]{1,64}");

  private static final String NOT_MATCHED =
      " AND NOT EXISTS (SELECT 1 FROM ledger.matches m WHERE m.reconciliation_id = ?"
          + " AND m.internal_transaction_id = t.transaction_id)";

  private static final String EXTERNAL_COLUMNS =
      "e.id, e.amount, COALESCE(e.date, e.created_at), COALESCE(e.currency, ''),"
          + " COALESCE(e.description, ''), COALESCE(e.reference, '')";

  private final EntityManager entityManager;

  public ReconCandidateRepository(EntityManager entityManager) {
    this.entityManager = entityManager;
  }

  /** The grouping of internal transactions {@code criteria} names, if it is a supported one. */
  public static Optional<GroupKey> internalGroupKey(String criteria) {
    return groupKey(criteria, INTERNAL_GROUP_COLUMNS, "t.meta_data->>?");
  }

  /** The grouping of external transactions {@code criteria} names, if it is a supported one. */
  public static Optional<GroupKey> externalGroupKey(String criteria) {
    return groupKey(criteria, EXTERNAL_GROUP_COLUMNS, null);
  }

  private static Optional<GroupKey> groupKey(
      String criteria, Map<String, String> columns, @Nullable String metaSql) {
    String column = columns.get(criteria);
    if (column != null) {
      return Optional.of(new GroupKey(column, null));
    }
    if (metaSql != null && criteria.startsWith(META_PREFIX)) {
      String key = criteria.substring(META_PREFIX.length());
      if (META_KEY.matcher(key).matches()) {
        return Optional.of(new GroupKey(metaSql, key));
      }
    }
    return Optional.empty();
  }

  /** Up to {@code limit} external transactions of the upload with an id after {@code after}. */
  public List<ReconTransactionRow> externalsAfter(
      String uploadId, @Nullable String after, int limit) {
    return work(c -> {
      try (PreparedStatement ps =
          c.prepareStatement(
              "SELECT "
                  + EXTERNAL_COLUMNS
                  + " FROM ledger.external_transactions e WHERE e.upload_id = ?"
                  + " AND (CAST(? AS text) IS NULL OR e.id COLLATE \"C\" > ?)"
                  + " ORDER BY e.id COLLATE \"C\" LIMIT ?")) {
        ps.setString(1, uploadId);
        ps.setString(2, after);
        ps.setString(3, after);
        ps.setInt(4, limit);
        return transactions(ps);
      }
    });
  }

  /**
   * Up to {@code limit} distinct non-empty external group keys of the upload after {@code after}.
   */
  public List<String> externalGroupKeysAfter(
      String uploadId, GroupKey key, @Nullable String after, int limit) {
    return work(c -> {
      try (PreparedStatement ps =
          c.prepareStatement(
              "SELECT DISTINCT k COLLATE \"C\" AS k FROM (SELECT "
                  + key.sql()
                  + " AS k FROM ledger.external_transactions e WHERE e.upload_id = ?) g"
                  + " WHERE k IS NOT NULL AND k <> ''"
                  + " AND (CAST(? AS text) IS NULL OR k COLLATE \"C\" > ?)"
                  + " ORDER BY 1 LIMIT ?")) {
        ps.setString(1, uploadId);
        ps.setString(2, after);
        ps.setString(3, after);
        ps.setInt(4, limit);
        List<String> keys = new ArrayList<>();
        try (ResultSet rs = ps.executeQuery()) {
          while (rs.next()) {
            keys.add(rs.getString(1));
          }
        }
        return keys;
      }
    });
  }

  /** The upload's external transactions of the given group keys, with their key, by id. */
  public List<Keyed> externalsInGroups(String uploadId, GroupKey key, Collection<String> keys) {
    if (keys.isEmpty()) {
      return List.of();
    }
    return work(c -> {
      try (PreparedStatement ps =
          c.prepareStatement(
              "SELECT "
                  + key.sql()
                  + ", "
                  + EXTERNAL_COLUMNS
                  + " FROM ledger.external_transactions e WHERE e.upload_id = ? AND "
                  + key.sql()
                  + " = ANY (?) ORDER BY e.id COLLATE \"C\"")) {
        ps.setString(1, uploadId);
        ps.setArray(2, c.createArrayOf("text", keys.toArray()));
        List<Keyed> out = new ArrayList<>();
        try (ResultSet rs = ps.executeQuery()) {
          while (rs.next()) {
            out.add(new Keyed(rs.getString(1), transaction(rs, 2)));
          }
        }
        return out;
      }
    });
  }

  /** An external transaction with its group key. */
  public record Keyed(String key, ReconTransactionRow transaction) {}

  /**
   * A page of {@code APPLIED} transactions within the bounds (each {@code null} bound is open) and
   * not yet matched in the run, oldest first.
   */
  public List<ReconTransactionRow> internalCandidates(
      String reconciliationId, Bounds bounds, int limit, long offset) {
    List<Object> params = new ArrayList<>();
    StringBuilder sql =
        new StringBuilder(
            "SELECT t.transaction_id, t.amount, t.created_at, t.currency,"
                + " COALESCE(t.description, ''), t.reference FROM ledger.transactions t"
                + " WHERE t.status = 'APPLIED'");
    if (bounds.minAmount() != null) {
      sql.append(" AND t.amount >= ?");
      params.add(bounds.minAmount());
    }
    if (bounds.maxAmount() != null) {
      sql.append(" AND t.amount <= ?");
      params.add(bounds.maxAmount());
    }
    if (bounds.minDate() != null) {
      sql.append(" AND t.created_at >= ?");
      params.add(ReconciliationRepository.utc(bounds.minDate()));
    }
    if (bounds.maxDate() != null) {
      sql.append(" AND t.created_at <= ?");
      params.add(ReconciliationRepository.utc(bounds.maxDate()));
    }
    if (bounds.currency() != null) {
      sql.append(" AND upper(t.currency) = upper(?)");
      params.add(bounds.currency());
    }
    sql.append(NOT_MATCHED);
    params.add(reconciliationId);
    sql.append(" ORDER BY t.created_at, t.id LIMIT ? OFFSET ?");
    params.add(limit);
    params.add(offset);
    return work(c -> {
      try (PreparedStatement ps = c.prepareStatement(sql.toString())) {
        bind(ps, params);
        return transactions(ps);
      }
    });
  }

  /**
   * A page of groups of {@code APPLIED}, not yet matched transactions by {@code key}, in key order,
   * whose summed amount, earliest date and currency (one currency, or mixed) are within the bounds.
   */
  public List<ReconGroupRow> internalGroups(
      String reconciliationId, GroupKey key, Bounds bounds, int limit, long offset) {
    List<Object> params = new ArrayList<>();
    StringBuilder sql =
        new StringBuilder(
            "SELECT g.k, sum(t.amount), min(t.created_at),"
                + " CASE WHEN count(DISTINCT t.currency) = 1 THEN min(t.currency) ELSE 'MIXED' END,"
                + " array_agg(t.transaction_id ORDER BY t.created_at, t.id),"
                + " array_agg(COALESCE(t.description, '') ORDER BY t.created_at, t.id),"
                + " array_agg(t.reference ORDER BY t.created_at, t.id)"
                + " FROM ledger.transactions t CROSS JOIN LATERAL (SELECT "
                + key.sql()
                + " AS k) g WHERE t.status = 'APPLIED' AND g.k IS NOT NULL AND g.k <> ''");
    if (key.parameter() != null) {
      params.add(key.parameter());
    }
    sql.append(NOT_MATCHED);
    params.add(reconciliationId);
    sql.append(" GROUP BY g.k HAVING TRUE");
    if (bounds.minAmount() != null) {
      sql.append(" AND sum(t.amount) >= ?");
      params.add(bounds.minAmount());
    }
    if (bounds.maxAmount() != null) {
      sql.append(" AND sum(t.amount) <= ?");
      params.add(bounds.maxAmount());
    }
    if (bounds.minDate() != null) {
      sql.append(" AND min(t.created_at) >= ?");
      params.add(ReconciliationRepository.utc(bounds.minDate()));
    }
    if (bounds.maxDate() != null) {
      sql.append(" AND min(t.created_at) <= ?");
      params.add(ReconciliationRepository.utc(bounds.maxDate()));
    }
    if (bounds.currency() != null) {
      sql.append(" AND (count(DISTINCT t.currency) > 1 OR upper(min(t.currency)) = upper(?))");
      params.add(bounds.currency());
    }
    sql.append(" ORDER BY g.k COLLATE \"C\" LIMIT ? OFFSET ?");
    params.add(limit);
    params.add(offset);
    return work(c -> {
      try (PreparedStatement ps = c.prepareStatement(sql.toString())) {
        bind(ps, params);
        List<ReconGroupRow> out = new ArrayList<>();
        try (ResultSet rs = ps.executeQuery()) {
          while (rs.next()) {
            out.add(
                new ReconGroupRow(
                    rs.getString(1),
                    rs.getBigDecimal(2),
                    rs.getObject(3, OffsetDateTime.class).toInstant(),
                    rs.getString(4),
                    strings(rs.getArray(5)),
                    strings(rs.getArray(6)),
                    strings(rs.getArray(7))));
          }
        }
        return out;
      }
    });
  }

  /** The given internal transactions (any status), in the order of {@code ids}. */
  public List<ReconTransactionRow> internals(List<String> ids) {
    if (ids.isEmpty()) {
      return List.of();
    }
    return work(c -> {
      try (PreparedStatement ps =
          c.prepareStatement(
              "SELECT t.transaction_id, t.amount, t.created_at, t.currency,"
                  + " COALESCE(t.description, ''), t.reference FROM ledger.transactions t"
                  + " WHERE t.transaction_id = ANY (?)"
                  + " ORDER BY array_position(?, t.transaction_id)")) {
        Array array = c.createArrayOf("text", ids.toArray());
        ps.setArray(1, array);
        ps.setArray(2, array);
        return transactions(ps);
      }
    });
  }

  /** Candidate bounds; each {@code null} is open. */
  public record Bounds(
      @Nullable BigDecimal minAmount,
      @Nullable BigDecimal maxAmount,
      @Nullable Instant minDate,
      @Nullable Instant maxDate,
      @Nullable String currency) {}

  private static void bind(PreparedStatement ps, List<Object> params) throws SQLException {
    for (int i = 0; i < params.size(); i++) {
      ps.setObject(i + 1, params.get(i));
    }
  }

  private static List<ReconTransactionRow> transactions(PreparedStatement ps) throws SQLException {
    List<ReconTransactionRow> out = new ArrayList<>();
    try (ResultSet rs = ps.executeQuery()) {
      while (rs.next()) {
        out.add(transaction(rs, 1));
      }
    }
    return out;
  }

  private static ReconTransactionRow transaction(ResultSet rs, int first) throws SQLException {
    return new ReconTransactionRow(
        rs.getString(first),
        rs.getBigDecimal(first + 1),
        rs.getObject(first + 2, OffsetDateTime.class).toInstant(),
        rs.getString(first + 3),
        rs.getString(first + 4),
        rs.getString(first + 5));
  }

  private static List<String> strings(Array array) throws SQLException {
    Object[] values = (Object[]) array.getArray();
    return Arrays.stream(values).map(v -> v == null ? "" : v.toString()).toList();
  }

  private <T> T work(ReconciliationRepository.Work<T> work) {
    return entityManager.unwrap(Session.class).doReturningWork(work::apply);
  }
}
