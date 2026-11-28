package com.jblink.ledger.service.model;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * {@code POST /accounts} (05 §8), validated at the boundary: either {@code balanceId}, or {@code
 * ledgerId} + {@code identityId} + {@code currency}. Blank values arrive as {@code null}.
 *
 * @param ledgerId as the client sent it ({@code general_ledger_id} for the general ledger)
 * @param name the account name, or {@code null} to take it from the identity
 * @param number the account number, or {@code null} to ask the generator
 * @param bankName the bank name, or {@code null} to ask the generator
 */
public record NewAccount(
    @Nullable String balanceId,
    @Nullable String ledgerId,
    @Nullable String identityId,
    @Nullable String currency,
    @Nullable String name,
    @Nullable String number,
    @Nullable String bankName,
    Map<String, Object> metaData) {

  public NewAccount {
    metaData = Collections.unmodifiableMap(new LinkedHashMap<>(metaData));
  }
}
