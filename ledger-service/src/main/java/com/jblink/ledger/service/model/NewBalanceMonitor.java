package com.jblink.ledger.service.model;

import java.math.BigDecimal;
import org.jspecify.annotations.Nullable;

/**
 * {@code POST /balance-monitors} once the request has passed web validation (05 §4).
 *
 * @param value the threshold in major units, already bounded ({@code Money.isBounded})
 * @param precision the scale factor, at least 1
 * @param trigger {@code edge}, {@code level}, or {@code null} for the default ({@code edge})
 */
public record NewBalanceMonitor(
    String balanceId,
    String field,
    String operator,
    BigDecimal value,
    long precision,
    @Nullable String callBackUrl,
    @Nullable String description,
    @Nullable String trigger) {}
