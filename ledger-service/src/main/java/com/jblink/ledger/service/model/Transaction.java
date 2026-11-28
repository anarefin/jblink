package com.jblink.ledger.service.model;

import com.jblink.ledger.common.enums.TransactionStatus;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * A stored transaction (01 §3.3) as clients see it, before the 05 §6.2 response rules (the {@code
 * inflight} lift and omitempty) are applied at the boundary.
 *
 * @param amount {@code precise_amount / precision}, exact (AM-5)
 * @param amountString the plain form of {@code amount}
 * @param skipQueue the request flag; not stored, so {@code false} for a row read back later
 * @param metaData as stored, including the server-owned flags (D-9)
 */
public record Transaction(
    String transactionId,
    @Nullable String parentTransaction,
    BigDecimal amount,
    String amountString,
    BigInteger preciseAmount,
    long precision,
    @Nullable BigDecimal overdraftLimit,
    @Nullable String source,
    @Nullable String destination,
    String reference,
    String currency,
    @Nullable String description,
    TransactionStatus status,
    @Nullable String hash,
    boolean allowOverdraft,
    boolean inflight,
    boolean skipQueue,
    boolean atomic,
    Instant createdAt,
    Instant effectiveDate,
    @Nullable Instant scheduledFor,
    @Nullable Instant inflightExpiryDate,
    @Nullable Instant inflightCommitDate,
    Map<String, Object> metaData) {

  public Transaction {
    metaData = Collections.unmodifiableMap(new LinkedHashMap<>(metaData));
  }
}
