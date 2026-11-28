package com.jblink.ledger.persistence.entity;

import com.jblink.ledger.common.enums.TransactionStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.hibernate.annotations.Generated;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.generator.EventType;
import org.hibernate.type.SqlTypes;
import org.jspecify.annotations.Nullable;

/**
 * A row of {@code ledger.transactions} (02 §2.7). Rows are append-only (TXN-1): every column but
 * {@code meta_data} is {@code updatable = false}, and a database trigger refuses any other change.
 * The chain columns belong to the hash chain (ticket 32) and are not mapped. {@code tenant_id}
 * comes from the column default.
 */
@Entity
@Table(name = "transactions")
public class TransactionEntity {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private @Nullable Long id;

  @Generated(event = EventType.INSERT)
  @Column(name = "tenant_id", insertable = false, updatable = false)
  private @Nullable String tenantId;

  @Column(name = "transaction_id", nullable = false, updatable = false)
  private String transactionId;

  @Column(name = "parent_transaction", updatable = false)
  private @Nullable String parentTransaction;

  @Column(name = "source", updatable = false)
  private @Nullable String source;

  @Column(name = "destination", updatable = false)
  private @Nullable String destination;

  @Column(name = "reference", nullable = false, updatable = false)
  private String reference;

  @Column(name = "amount", nullable = false, updatable = false)
  private BigDecimal amount;

  @Column(name = "precise_amount", nullable = false, updatable = false, precision = 78)
  private BigInteger preciseAmount;

  @Column(name = "precision", nullable = false, updatable = false)
  private long precision;

  @Column(name = "currency", nullable = false, updatable = false)
  private String currency;

  @Column(name = "description", updatable = false)
  private @Nullable String description;

  @Enumerated(EnumType.STRING)
  @Column(name = "status", nullable = false, updatable = false)
  private TransactionStatus status;

  @Column(name = "hash", updatable = false)
  private @Nullable String hash;

  @Column(name = "allow_overdraft", nullable = false, updatable = false)
  private boolean allowOverdraft;

  @Column(name = "overdraft_limit", updatable = false)
  private @Nullable BigDecimal overdraftLimit;

  @Column(name = "inflight", nullable = false, updatable = false)
  private boolean inflight;

  @Column(name = "atomic", nullable = false, updatable = false)
  private boolean atomic;

  @Column(name = "created_at", nullable = false, updatable = false)
  private Instant createdAt;

  @Column(name = "effective_date", nullable = false, updatable = false)
  private Instant effectiveDate;

  @Column(name = "scheduled_for", updatable = false)
  private @Nullable Instant scheduledFor;

  @Column(name = "inflight_expiry_date", updatable = false)
  private @Nullable Instant inflightExpiryDate;

  @Column(name = "inflight_commit_date", updatable = false)
  private @Nullable Instant inflightCommitDate;

  @JdbcTypeCode(SqlTypes.JSON)
  @Column(name = "meta_data", nullable = false)
  private Map<String, Object> metaData = new LinkedHashMap<>();

  @Column(name = "request_fingerprint", updatable = false)
  private byte @Nullable [] requestFingerprint;

  protected TransactionEntity() {
    this.transactionId = "";
    this.reference = "";
    this.amount = BigDecimal.ZERO;
    this.preciseAmount = BigInteger.ZERO;
    this.currency = "";
    this.status = TransactionStatus.QUEUED;
    this.createdAt = Instant.EPOCH;
    this.effectiveDate = Instant.EPOCH;
  }

  /** A new row with its required columns; everything else is set before insert. */
  public TransactionEntity(
      String transactionId,
      String reference,
      BigDecimal amount,
      BigInteger preciseAmount,
      long precision,
      String currency,
      TransactionStatus status,
      Instant createdAt,
      Instant effectiveDate) {
    this.transactionId = transactionId;
    this.reference = reference;
    this.amount = amount;
    this.preciseAmount = preciseAmount;
    this.precision = precision;
    this.currency = currency;
    this.status = status;
    this.createdAt = createdAt;
    this.effectiveDate = effectiveDate;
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

  public String getTransactionId() {
    return transactionId;
  }

  public @Nullable String getParentTransaction() {
    return parentTransaction;
  }

  public void setParentTransaction(@Nullable String parentTransaction) {
    this.parentTransaction = parentTransaction;
  }

  public @Nullable String getSource() {
    return source;
  }

  public void setSource(@Nullable String source) {
    this.source = source;
  }

  public @Nullable String getDestination() {
    return destination;
  }

  public void setDestination(@Nullable String destination) {
    this.destination = destination;
  }

  public String getReference() {
    return reference;
  }

  public BigDecimal getAmount() {
    return amount;
  }

  public BigInteger getPreciseAmount() {
    return preciseAmount;
  }

  public long getPrecision() {
    return precision;
  }

  public String getCurrency() {
    return currency;
  }

  public @Nullable String getDescription() {
    return description;
  }

  public void setDescription(@Nullable String description) {
    this.description = description;
  }

  public TransactionStatus getStatus() {
    return status;
  }

  public @Nullable String getHash() {
    return hash;
  }

  public void setHash(@Nullable String hash) {
    this.hash = hash;
  }

  public boolean isAllowOverdraft() {
    return allowOverdraft;
  }

  public void setAllowOverdraft(boolean allowOverdraft) {
    this.allowOverdraft = allowOverdraft;
  }

  public @Nullable BigDecimal getOverdraftLimit() {
    return overdraftLimit;
  }

  public void setOverdraftLimit(@Nullable BigDecimal overdraftLimit) {
    this.overdraftLimit = overdraftLimit;
  }

  public boolean isInflight() {
    return inflight;
  }

  public void setInflight(boolean inflight) {
    this.inflight = inflight;
  }

  public boolean isAtomic() {
    return atomic;
  }

  public void setAtomic(boolean atomic) {
    this.atomic = atomic;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public Instant getEffectiveDate() {
    return effectiveDate;
  }

  public @Nullable Instant getScheduledFor() {
    return scheduledFor;
  }

  public void setScheduledFor(@Nullable Instant scheduledFor) {
    this.scheduledFor = scheduledFor;
  }

  public @Nullable Instant getInflightExpiryDate() {
    return inflightExpiryDate;
  }

  public void setInflightExpiryDate(@Nullable Instant inflightExpiryDate) {
    this.inflightExpiryDate = inflightExpiryDate;
  }

  public @Nullable Instant getInflightCommitDate() {
    return inflightCommitDate;
  }

  public void setInflightCommitDate(@Nullable Instant inflightCommitDate) {
    this.inflightCommitDate = inflightCommitDate;
  }

  public Map<String, Object> getMetaData() {
    return metaData;
  }

  /** The only column that may change after insert (ticket 11), besides the chain columns. */
  public void setMetaData(Map<String, Object> metaData) {
    this.metaData = new LinkedHashMap<>(metaData);
  }

  public byte @Nullable [] getRequestFingerprint() {
    return requestFingerprint == null ? null : requestFingerprint.clone();
  }

  /** D-13 (ticket 09): only before insert, on the row carrying the client's reference. */
  public void setRequestFingerprint(byte @Nullable [] requestFingerprint) {
    this.requestFingerprint = requestFingerprint == null ? null : requestFingerprint.clone();
  }
}
