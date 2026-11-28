package com.jblink.ledger.web.dto.response;

import java.time.Instant;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * An account (05 §8) in Jblink's {@code model.Account} order. {@code ledger}, {@code balance} and
 * {@code identity} are {@code null} unless {@code include} asked for them, as in Jblink.
 */
public record AccountResponse(
    String accountId,
    String name,
    String number,
    String bankName,
    String currency,
    String balanceId,
    String identityId,
    String ledgerId,
    @Nullable LedgerResponse ledger,
    @Nullable BalanceResponse balance,
    @Nullable IdentityResponse identity,
    Instant createdAt,
    Map<String, Object> metaData) {}
