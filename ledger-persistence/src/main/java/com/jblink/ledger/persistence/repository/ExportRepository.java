package com.jblink.ledger.persistence.repository;

import com.jblink.ledger.persistence.config.AdminDatabase;
import jakarta.persistence.EntityManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code ledger.exports} and the streamed CSV reads (jledger 17, V117.1). Writes and the streamed
 * reads are native SQL under RLS (the bound tenant only); {@link #findAny} reads one export by id
 * over the {@code ledger_admin} pool for the platform admin, whose requests are bound to no tenant.
 */
@Repository
public class ExportRepository {

  /** One export job. */
  public record Row(
      String exportId,
      String tenantId,
      LocalDate from,
      LocalDate to,
      List<String> kinds,
      String trigger,
      String status,
      Map<String, Object> objectKeys,
      Map<String, Object> rowCounts,
      @Nullable String error,
      Instant createdAt,
      @Nullable Instant startedAt,
      @Nullable Instant completedAt) {}

  /** The transaction CSV's columns, in order. */
  public static final List<String> TRANSACTION_COLUMNS =
      List.of(
          "transaction_id",
          "parent_transaction",
          "reference",
          "source",
          "destination",
          "amount",
          "precise_amount",
          "precision",
          "currency",
          "status",
          "description",
          "effective_date",
          "created_at",
          "chain_seq",
          "chain_hash",
          "meta_data");

  /** The balance snapshot CSV's columns, in order. */
  public static final List<String> SNAPSHOT_COLUMNS =
      List.of(
          "business_date",
          "snapshot_time",
          "balance_id",
          "ledger_id",
          "currency",
          "balance",
          "credit_balance",
          "debit_balance",
          "inflight_balance",
          "inflight_credit_balance",
          "inflight_debit_balance",
          "last_tx_id",
          "last_tx_seq");

  /** Rows fetched per round trip while streaming. */
  static final int FETCH_SIZE = 1000;

  private static final String TIME = "'YYYY-MM-DD\"T\"HH24:MI:SS.US\"Z\"'";

  static final String TRANSACTIONS =
      """
      SELECT transaction_id, parent_transaction, reference, source, destination,
             CAST(amount AS text), CAST(precise_amount AS text), CAST(precision AS text), currency,
             status, description,
             to_char(effective_date AT TIME ZONE 'UTC', %1$s),
             to_char(created_at AT TIME ZONE 'UTC', %1$s),
             CAST(chain_seq AS text), chain_hash, CAST(meta_data AS text)
      FROM ledger.transactions
      WHERE created_at >= :from AND created_at < :to
      ORDER BY created_at, id
      """
          .formatted(TIME);

  /**
   * EOD snapshots by business date; ad hoc ones (no business date) by snapshot time in the range.
   */
  static final String SNAPSHOTS =
      """
      SELECT CAST(business_date AS text), to_char(snapshot_time AT TIME ZONE 'UTC', %1$s),
             balance_id, ledger_id, currency, CAST(balance AS text), CAST(credit_balance AS text),
             CAST(debit_balance AS text), CAST(inflight_balance AS text),
             CAST(inflight_credit_balance AS text), CAST(inflight_debit_balance AS text),
             last_tx_id, CAST(last_tx_seq AS text)
      FROM ledger.balance_snapshots
      WHERE (business_date BETWEEN CAST(:fromDate AS date) AND CAST(:toDate AS date))
         OR (business_date IS NULL AND snapshot_time >= :from AND snapshot_time < :to)
      ORDER BY snapshot_time, id
      """
          .formatted(TIME);

  private static final String COLUMNS =
      "export_id, tenant_id, CAST(from_date AS text), CAST(to_date AS text),"
          + " array_to_string(kinds, ','), trigger, status, CAST(object_keys AS text),"
          + " CAST(row_counts AS text), error, created_at, started_at, completed_at";

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};

  private final EntityManager entityManager;
  private final JdbcClient admin;

  public ExportRepository(EntityManager entityManager, AdminDatabase adminDatabase) {
    this.entityManager = entityManager;
    this.admin = JdbcClient.create(adminDatabase.dataSource());
  }

  /** Records a pending export of the bound tenant. */
  public void insert(
      String exportId, LocalDate from, LocalDate to, List<String> kinds, String trigger) {
    entityManager
        .createNativeQuery(
            "INSERT INTO ledger.exports (export_id, from_date, to_date, kinds, trigger, status)"
                + " VALUES (:id, CAST(:from AS date), CAST(:to AS date),"
                + " string_to_array(:kinds, ','), :trigger, 'pending')")
        .setParameter("id", exportId)
        .setParameter("from", from.toString())
        .setParameter("to", to.toString())
        .setParameter("kinds", String.join(",", kinds))
        .setParameter("trigger", trigger)
        .executeUpdate();
  }

  /** The bound tenant's export {@code exportId}. */
  public Optional<Row> find(String exportId) {
    @SuppressWarnings("unchecked")
    List<Object[]> rows =
        entityManager
            .createNativeQuery("SELECT " + COLUMNS + " FROM ledger.exports WHERE export_id = :id")
            .setParameter("id", exportId)
            .getResultList();
    return rows.stream().findFirst().map(ExportRepository::map);
  }

  /** Any tenant's export {@code exportId}, over the {@code ledger_admin} pool. */
  public Optional<Row> findAny(String exportId) {
    return admin
        .sql("SELECT " + COLUMNS + " FROM ledger.exports WHERE export_id = ?")
        .param(exportId)
        .query(ExportRepository::mapRow)
        .optional();
  }

  /**
   * Moves a {@code pending} export to {@code running}.
   *
   * @return {@code false} when it was not pending (already started, or swept as stale)
   */
  public boolean markRunning(String exportId, Instant at) {
    return entityManager
            .createNativeQuery(
                "UPDATE ledger.exports SET status = 'running', started_at = :at"
                    + " WHERE export_id = :id AND status = 'pending'")
            .setParameter("id", exportId)
            .setParameter("at", Timestamp.from(at))
            .executeUpdate()
        == 1;
  }

  /**
   * Moves a {@code running} export to {@code done}.
   *
   * @return {@code false} when it was no longer running (swept as stale meanwhile)
   */
  public boolean markDone(
      String exportId, Map<String, String> objectKeys, Map<String, Long> rowCounts, Instant at) {
    return entityManager
            .createNativeQuery(
                "UPDATE ledger.exports SET status = 'done', object_keys = CAST(:keys AS jsonb),"
                    + " row_counts = CAST(:counts AS jsonb), completed_at = :at"
                    + " WHERE export_id = :id AND status = 'running'")
            .setParameter("id", exportId)
            .setParameter("keys", JSON.writeValueAsString(objectKeys))
            .setParameter("counts", JSON.writeValueAsString(rowCounts))
            .setParameter("at", Timestamp.from(at))
            .executeUpdate()
        == 1;
  }

  /** Marks an unfinished export {@code failed}; a finished one is left alone. */
  public void markFailed(String exportId, String error, Instant at) {
    entityManager
        .createNativeQuery(
            "UPDATE ledger.exports SET status = 'failed', error = :error, completed_at = :at"
                + " WHERE export_id = :id AND status IN ('pending', 'running')")
        .setParameter("id", exportId)
        .setParameter("error", error)
        .setParameter("at", Timestamp.from(at))
        .executeUpdate();
  }

  /**
   * Marks the bound tenant's exports {@code pending} or {@code running} since before {@code before}
   * (by {@code started_at}, else {@code created_at}) {@code failed} with {@code error}.
   *
   * @return the export ids marked
   */
  public List<String> failStale(Instant before, String error, Instant at) {
    @SuppressWarnings("unchecked")
    List<String> ids =
        entityManager
            .createNativeQuery(
                "UPDATE ledger.exports SET status = 'failed', error = :error, completed_at = :at"
                    + " WHERE status IN ('pending', 'running')"
                    + " AND COALESCE(started_at, created_at) < :before"
                    + " RETURNING export_id")
            .setParameter("error", error)
            .setParameter("at", Timestamp.from(at))
            .setParameter("before", Timestamp.from(before))
            .getResultList();
    return ids;
  }

  /**
   * Streams the bound tenant's transactions created in {@code [from, to)} to {@code row}, oldest
   * first, {@value #FETCH_SIZE} rows per round trip. Each row has {@link #TRANSACTION_COLUMNS}
   * values, empty for null. Call inside a read-only transaction, so the cursor streams.
   */
  public long streamTransactions(Instant from, Instant to, Consumer<String[]> row) {
    return stream(
        entityManager
            .createNativeQuery(TRANSACTIONS)
            .setParameter("from", Timestamp.from(from))
            .setParameter("to", Timestamp.from(to)),
        row);
  }

  /**
   * Streams the bound tenant's balance snapshots: EOD snapshots of business dates {@code
   * fromDate..toDate} and ad hoc snapshots taken in {@code [from, to)}. Each row has {@link
   * #SNAPSHOT_COLUMNS} values.
   */
  public long streamSnapshots(
      LocalDate fromDate, LocalDate toDate, Instant from, Instant to, Consumer<String[]> row) {
    return stream(
        entityManager
            .createNativeQuery(SNAPSHOTS)
            .setParameter("fromDate", fromDate.toString())
            .setParameter("toDate", toDate.toString())
            .setParameter("from", Timestamp.from(from))
            .setParameter("to", Timestamp.from(to)),
        row);
  }

  private static long stream(jakarta.persistence.Query query, Consumer<String[]> row) {
    long count = 0;
    @SuppressWarnings("unchecked")
    Stream<Object[]> rows =
        query
            .setHint("org.hibernate.fetchSize", FETCH_SIZE)
            .setHint("org.hibernate.readOnly", true)
            .getResultStream();
    try (rows) {
      var it = rows.iterator();
      while (it.hasNext()) {
        Object[] r = it.next();
        row.accept(Arrays.stream(r).map(v -> v == null ? "" : v.toString()).toArray(String[]::new));
        count++;
      }
    }
    return count;
  }

  private static Row mapRow(ResultSet rs, int n) throws SQLException {
    return new Row(
        rs.getString(1),
        rs.getString(2),
        LocalDate.parse(rs.getString(3)),
        LocalDate.parse(rs.getString(4)),
        List.of(rs.getString(5).split(",")),
        rs.getString(6),
        rs.getString(7),
        new LinkedHashMap<>(JSON.readValue(rs.getString(8), MAP)),
        new LinkedHashMap<>(JSON.readValue(rs.getString(9), MAP)),
        rs.getString(10),
        rs.getObject(11, OffsetDateTime.class).toInstant(),
        time(rs.getObject(12, OffsetDateTime.class)),
        time(rs.getObject(13, OffsetDateTime.class)));
  }

  private static Row map(Object[] r) {
    return new Row(
        (String) r[0],
        (String) r[1],
        LocalDate.parse((String) r[2]),
        LocalDate.parse((String) r[3]),
        List.of(((String) r[4]).split(",")),
        (String) r[5],
        (String) r[6],
        new LinkedHashMap<>(JSON.readValue((String) r[7], MAP)),
        new LinkedHashMap<>(JSON.readValue((String) r[8], MAP)),
        (String) r[9],
        EodRunRepository.instant(r[10]),
        r[11] == null ? null : EodRunRepository.instant(r[11]),
        r[12] == null ? null : EodRunRepository.instant(r[12]));
  }

  private static @Nullable Instant time(@Nullable OffsetDateTime t) {
    return t == null ? null : t.toInstant();
  }
}
