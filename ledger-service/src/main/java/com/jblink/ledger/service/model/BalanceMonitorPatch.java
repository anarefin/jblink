package com.jblink.ledger.service.model;

import java.math.BigDecimal;
import org.jspecify.annotations.Nullable;

/**
 * {@code PUT /balance-monitors/{id}}, a partial update (05 §4; Jblink {@code UpdateMonitor}): an
 * absent field keeps the stored one. Presence is tracked where the value alone cannot tell (a sent
 * {@code ""} description clears it; a sent {@code 0} value is a real threshold).
 *
 * @param fieldSent whether the body had a {@code condition.field} key (even empty)
 * @param operatorSent whether the body had a {@code condition.operator} key (even empty)
 * @param valueSent whether the body had a {@code condition.value} key
 * @param descriptionSent whether the body had a {@code description} key
 * @param precision the sent scale, {@code null} or 0 when not sent
 */
public record BalanceMonitorPatch(
    @Nullable String balanceId,
    @Nullable String field,
    boolean fieldSent,
    @Nullable String operator,
    boolean operatorSent,
    @Nullable BigDecimal value,
    boolean valueSent,
    @Nullable Long precision,
    @Nullable String description,
    boolean descriptionSent,
    @Nullable String trigger) {}
