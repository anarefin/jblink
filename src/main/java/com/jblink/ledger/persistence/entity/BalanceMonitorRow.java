package com.jblink.ledger.persistence.entity;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * A row of {@code ledger.balance_monitors} (02 §2.6), read through native SQL. {@code callBackUrl}
 * is stored but never leaves the service layer in a response (01 §3.5).
 */
public record BalanceMonitorRow(
    String monitorId,
    String balanceId,
    String field,
    String operator,
    BigDecimal value,
    long precision,
    BigInteger preciseValue,
    @Nullable String description,
    @Nullable String callBackUrl,
    String trigger,
    boolean conditionState,
    long stateVersion,
    Instant createdAt) {}
