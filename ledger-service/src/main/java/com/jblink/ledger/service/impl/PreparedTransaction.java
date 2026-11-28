package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.enums.TransactionStatus;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * A transaction row ready to be written (03 §3 step 2): ids, amounts, hash, timestamps and the
 * mirrored flags are final. {@code source} and {@code destination} are balance ids once {@link
 * IndicatorResolver} has run. Splits (ticket 10), queue copies (13) and inflight children (20)
 * derive their rows from one of these.
 *
 * @param status the status the row is stored with
 * @param skipQueue the request flag, echoed in the response but not stored
 */
public record PreparedTransaction(
    String transactionId,
    @Nullable String parentTransaction,
    String reference,
    BigDecimal amount,
    BigInteger preciseAmount,
    long precision,
    String currency,
    String description,
    String source,
    String destination,
    boolean allowOverdraft,
    BigDecimal overdraftLimit,
    boolean inflight,
    boolean atomic,
    boolean skipQueue,
    TransactionStatus status,
    String hash,
    Instant createdAt,
    Instant effectiveDate,
    @Nullable Instant scheduledFor,
    @Nullable Instant inflightExpiryDate,
    @Nullable Instant inflightCommitDate,
    Map<String, Object> metaData) {

  public PreparedTransaction {
    metaData = Collections.unmodifiableMap(new LinkedHashMap<>(metaData));
  }

  /**
   * This transaction with {@code extra} merged over its {@code meta_data}: for server-owned keys
   * that {@code TransactionPreparer} strips from requests (the lineage processor, ticket 37).
   */
  public PreparedTransaction withMetaData(Map<String, Object> extra) {
    Map<String, Object> merged = new LinkedHashMap<>(metaData);
    merged.putAll(extra);
    return new PreparedTransaction(
        transactionId,
        parentTransaction,
        reference,
        amount,
        preciseAmount,
        precision,
        currency,
        description,
        source,
        destination,
        allowOverdraft,
        overdraftLimit,
        inflight,
        atomic,
        skipQueue,
        status,
        hash,
        createdAt,
        effectiveDate,
        scheduledFor,
        inflightExpiryDate,
        inflightCommitDate,
        merged);
  }

  /** This transaction between the resolved balance ids. */
  public PreparedTransaction between(String sourceId, String destinationId) {
    return new PreparedTransaction(
        transactionId,
        parentTransaction,
        reference,
        amount,
        preciseAmount,
        precision,
        currency,
        description,
        sourceId,
        destinationId,
        allowOverdraft,
        overdraftLimit,
        inflight,
        atomic,
        skipQueue,
        status,
        hash,
        createdAt,
        effectiveDate,
        scheduledFor,
        inflightExpiryDate,
        inflightCommitDate,
        metaData);
  }
}
