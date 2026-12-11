package com.jblink.ledger.persistence.repository;

import jakarta.persistence.EntityManager;
import java.math.BigInteger;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code ledger.eod_runs} and the EOD integrity sums (jledger 17, V117.1), native SQL under RLS:
 * the bound tenant's rows only.
 */
@Repository
public class EodRunRepository {

  /** One stored EOD run. */
  public record Row(
      String tenantId,
      LocalDate businessDate,
      String timezone,
      Instant snapshotTime,
      int snapshots,
      boolean passed,
      Map<String, Object> details,
      Instant createdAt) {}

  /** Per currency: the sum of {@code balance} and the number of snapshots. */
  public record CurrencySum(String currency, BigInteger sum, long snapshots) {}

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};

  static final String SUMS =
      """
      SELECT currency, CAST(SUM(balance) AS text), count(*)
      FROM ledger.balance_snapshots
      WHERE business_date = CAST(:businessDate AS date)
      GROUP BY currency ORDER BY currency
      """;

  static final String FIND =
      """
      SELECT tenant_id, business_date, timezone, snapshot_time, snapshots, passed,
             CAST(details AS text), created_at
      FROM ledger.eod_runs WHERE business_date = CAST(:businessDate AS date)
      """;

  private final EntityManager entityManager;

  public EodRunRepository(EntityManager entityManager) {
    this.entityManager = entityManager;
  }

  /** The bound tenant's run for {@code businessDate}, if any. */
  public Optional<Row> find(LocalDate businessDate) {
    @SuppressWarnings("unchecked")
    List<Object[]> rows =
        entityManager
            .createNativeQuery(FIND)
            .setParameter("businessDate", businessDate.toString())
            .getResultList();
    return rows.stream().findFirst().map(EodRunRepository::map);
  }

  /** The bound tenant's latest closed business date, if any (the EOD catch-up starts after it). */
  public Optional<LocalDate> lastClosed() {
    Object value =
        entityManager
            .createNativeQuery("SELECT CAST(max(business_date) AS text) FROM ledger.eod_runs")
            .getSingleResult();
    return Optional.ofNullable(value).map(v -> LocalDate.parse(v.toString()));
  }

  /** The bound tenant's EOD snapshot sums for {@code businessDate}, by currency. */
  public List<CurrencySum> sums(LocalDate businessDate) {
    @SuppressWarnings("unchecked")
    List<Object[]> rows =
        entityManager
            .createNativeQuery(SUMS)
            .setParameter("businessDate", businessDate.toString())
            .getResultList();
    return rows.stream()
        .map(r ->
            new CurrencySum(
                (String) r[0], new BigInteger((String) r[1]), ((Number) r[2]).longValue()))
        .toList();
  }

  /**
   * Records the bound tenant's run.
   *
   * @return {@code false} when that business date was already recorded
   */
  public boolean insert(
      LocalDate businessDate,
      String timezone,
      Instant snapshotTime,
      int snapshots,
      boolean passed,
      Map<String, Object> details) {
    return entityManager
            .createNativeQuery(
                "INSERT INTO ledger.eod_runs"
                    + " (business_date, timezone, snapshot_time, snapshots, passed, details)"
                    + " VALUES (CAST(:businessDate AS date), :timezone, :snapshotTime, :snapshots,"
                    + " :passed, CAST(:details AS jsonb))"
                    + " ON CONFLICT (tenant_id, business_date) DO NOTHING")
            .setParameter("businessDate", businessDate.toString())
            .setParameter("timezone", timezone)
            .setParameter("snapshotTime", Timestamp.from(snapshotTime))
            .setParameter("snapshots", snapshots)
            .setParameter("passed", passed)
            .setParameter("details", JSON.writeValueAsString(details))
            .executeUpdate()
        == 1;
  }

  private static Row map(Object[] r) {
    return new Row(
        (String) r[0],
        LocalDate.parse(r[1].toString()),
        (String) r[2],
        instant(r[3]),
        ((Number) r[4]).intValue(),
        (Boolean) r[5],
        new LinkedHashMap<>(JSON.readValue((String) r[6], MAP)),
        instant(r[7]));
  }

  static Instant instant(Object value) {
    return switch (value) {
      case Instant i -> i;
      case OffsetDateTime o -> o.toInstant();
      case Timestamp t -> t.toInstant();
      default -> throw new IllegalStateException("unexpected time " + value.getClass());
    };
  }
}
