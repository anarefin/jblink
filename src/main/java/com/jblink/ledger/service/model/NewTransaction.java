package com.jblink.ledger.service.model;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * {@code POST /transactions} (05 §6.1), validated at the boundary. Exactly one of {@code amount}
 * and {@code preciseAmount} is set (AM-3).
 *
 * @param amount in major units, or {@code null} when {@code preciseAmount} is sent
 * @param preciseAmount in minor units, or {@code null} when {@code amount} is sent
 * @param precision the scale factor as sent; 0 means 1 (AM-2)
 * @param source a balance id or an {@code @indicator}
 * @param destination a balance id or an {@code @indicator}
 * @param overdraftLimit in major units (AM-8); 0 when not sent
 * @param effectiveDate defaults to {@code created_at} when {@code null}
 */
public record NewTransaction(
    @Nullable BigDecimal amount,
    @Nullable BigInteger preciseAmount,
    long precision,
    String reference,
    String description,
    String currency,
    String source,
    String destination,
    boolean allowOverdraft,
    BigDecimal overdraftLimit,
    boolean inflight,
    boolean atomic,
    boolean skipQueue,
    @Nullable Instant effectiveDate,
    @Nullable Instant scheduledFor,
    @Nullable Instant inflightExpiryDate,
    @Nullable Instant inflightCommitDate,
    Map<String, Object> metaData) {

  public NewTransaction {
    metaData = Collections.unmodifiableMap(new LinkedHashMap<>(metaData));
  }
}
