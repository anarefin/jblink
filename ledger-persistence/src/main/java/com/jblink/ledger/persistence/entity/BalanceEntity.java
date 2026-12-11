package com.jblink.ledger.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigInteger;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.hibernate.annotations.ColumnTransformer;
import org.hibernate.annotations.Generated;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.generator.EventType;
import org.hibernate.type.SqlTypes;
import org.jspecify.annotations.Nullable;

/**
 * A row of {@code ledger.balances} (02 §2.4). Amounts are {@code NUMERIC(78,0)} minor units (AM-1).
 * Every amount, the version, the currency and the precision are {@code updatable = false}: balances
 * are never written by dirty checking (A-8), only inserted empty here and later changed by native,
 * version-checked {@code UPDATE}s (ticket 08). {@code tenant_id} comes from the column default, as
 * for every tenant table.
 *
 * <p>Hot balances (jledger 14, D-114): when {@code shard_count} is set, the amounts live in {@code
 * ledger.balance_shards} and every amount column and the version are read as this row's value plus
 * the shards' sum ({@code ledger.shard_sum}, STABLE, so one load sees one snapshot). The same
 * expressions back the {@code ledger.balances_aggregate} view used by native reads.
 */
@Entity
@Table(name = "balances")
public class BalanceEntity {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private @Nullable Long id;

  @Generated(event = EventType.INSERT)
  @Column(name = "tenant_id", insertable = false, updatable = false)
  private @Nullable String tenantId;

  @Column(name = "balance_id", nullable = false, updatable = false)
  private String balanceId;

  @Column(name = "ledger_id", nullable = false, updatable = false)
  private String ledgerId;

  @Column(name = "identity_id")
  private @Nullable String identityId;

  @Column(name = "indicator", updatable = false)
  private @Nullable String indicator;

  @Column(name = "currency", nullable = false, updatable = false)
  private String currency;

  @Column(name = "precision", updatable = false)
  private @Nullable Long precision;

  @ColumnTransformer(
      read =
          "CASE WHEN shard_count IS NULL THEN balance ELSE balance"
              + " + ledger.shard_sum(balance_id, 1) END")
  @Column(name = "balance", nullable = false, updatable = false, precision = 78)
  private BigInteger balance = BigInteger.ZERO;

  @ColumnTransformer(
      read =
          "CASE WHEN shard_count IS NULL THEN credit_balance ELSE credit_balance"
              + " + ledger.shard_sum(balance_id, 2) END")
  @Column(name = "credit_balance", nullable = false, updatable = false, precision = 78)
  private BigInteger creditBalance = BigInteger.ZERO;

  @ColumnTransformer(
      read =
          "CASE WHEN shard_count IS NULL THEN debit_balance ELSE debit_balance"
              + " + ledger.shard_sum(balance_id, 3) END")
  @Column(name = "debit_balance", nullable = false, updatable = false, precision = 78)
  private BigInteger debitBalance = BigInteger.ZERO;

  @ColumnTransformer(
      read =
          "CASE WHEN shard_count IS NULL THEN inflight_balance ELSE inflight_balance"
              + " + ledger.shard_sum(balance_id, 4) END")
  @Column(name = "inflight_balance", nullable = false, updatable = false, precision = 78)
  private BigInteger inflightBalance = BigInteger.ZERO;

  @ColumnTransformer(
      read =
          "CASE WHEN shard_count IS NULL THEN inflight_credit_balance ELSE inflight_credit_balance"
              + " + ledger.shard_sum(balance_id, 5) END")
  @Column(name = "inflight_credit_balance", nullable = false, updatable = false, precision = 78)
  private BigInteger inflightCreditBalance = BigInteger.ZERO;

  @ColumnTransformer(
      read =
          "CASE WHEN shard_count IS NULL THEN inflight_debit_balance ELSE inflight_debit_balance"
              + " + ledger.shard_sum(balance_id, 6) END")
  @Column(name = "inflight_debit_balance", nullable = false, updatable = false, precision = 78)
  private BigInteger inflightDebitBalance = BigInteger.ZERO;

  @ColumnTransformer(
      read =
          "CASE WHEN shard_count IS NULL THEN version ELSE version"
              + " + CAST(ledger.shard_sum(balance_id, 7) AS bigint) END")
  @Column(name = "version", nullable = false, updatable = false)
  private long version = 1;

  @Column(name = "shard_count", updatable = false)
  private @Nullable Integer shardCount;

  @Column(name = "track_fund_lineage", nullable = false)
  private boolean trackFundLineage;

  @Column(name = "allocation_strategy", nullable = false)
  private String allocationStrategy = "FIFO";

  @Column(name = "inflight_expires_at", updatable = false)
  private @Nullable Instant inflightExpiresAt;

  @Generated(event = EventType.INSERT)
  @Column(name = "created_at", insertable = false, updatable = false)
  private @Nullable Instant createdAt;

  @JdbcTypeCode(SqlTypes.JSON)
  @Column(name = "meta_data", nullable = false)
  private Map<String, Object> metaData = new LinkedHashMap<>();

  protected BalanceEntity() {
    this.balanceId = "";
    this.ledgerId = "";
    this.currency = "";
  }

  /** An empty balance (every sum 0, version 1) in {@code ledgerId}, stored form. */
  public BalanceEntity(String balanceId, String ledgerId, String currency) {
    this.balanceId = balanceId;
    this.ledgerId = ledgerId;
    this.currency = currency;
  }

  public @Nullable Long getId() {
    return id;
  }

  public String getTenantId() {
    if (tenantId == null) {
      throw new IllegalStateException("tenant_id is assigned by the database on insert");
    }
    return tenantId;
  }

  public String getBalanceId() {
    return balanceId;
  }

  public String getLedgerId() {
    return ledgerId;
  }

  public @Nullable String getIdentityId() {
    return identityId;
  }

  public void setIdentityId(@Nullable String identityId) {
    this.identityId = identityId;
  }

  public @Nullable String getIndicator() {
    return indicator;
  }

  public void setIndicator(@Nullable String indicator) {
    this.indicator = indicator;
  }

  public String getCurrency() {
    return currency;
  }

  public @Nullable Long getPrecision() {
    return precision;
  }

  /** Only before insert: afterwards precision is fixed by the version-checked update (D-15). */
  public void setPrecision(@Nullable Long precision) {
    this.precision = precision;
  }

  public BigInteger getBalance() {
    return balance;
  }

  public BigInteger getCreditBalance() {
    return creditBalance;
  }

  public BigInteger getDebitBalance() {
    return debitBalance;
  }

  public BigInteger getInflightBalance() {
    return inflightBalance;
  }

  public BigInteger getInflightCreditBalance() {
    return inflightCreditBalance;
  }

  public BigInteger getInflightDebitBalance() {
    return inflightDebitBalance;
  }

  public long getVersion() {
    return version;
  }

  /** The hot balance's shard count (8, 16, 32 or 64), or {@code null} for an ordinary balance. */
  public @Nullable Integer getShardCount() {
    return shardCount;
  }

  /** Only before insert: the count is immutable afterwards (D-114). */
  public void setShardCount(@Nullable Integer shardCount) {
    this.shardCount = shardCount;
  }

  public boolean isTrackFundLineage() {
    return trackFundLineage;
  }

  public void setTrackFundLineage(boolean trackFundLineage) {
    this.trackFundLineage = trackFundLineage;
  }

  public String getAllocationStrategy() {
    return allocationStrategy;
  }

  public void setAllocationStrategy(String allocationStrategy) {
    this.allocationStrategy = allocationStrategy;
  }

  public @Nullable Instant getInflightExpiresAt() {
    return inflightExpiresAt;
  }

  public @Nullable Instant getCreatedAt() {
    return createdAt;
  }

  public Map<String, Object> getMetaData() {
    return metaData;
  }

  public void setMetaData(Map<String, Object> metaData) {
    this.metaData = new LinkedHashMap<>(metaData);
  }
}
