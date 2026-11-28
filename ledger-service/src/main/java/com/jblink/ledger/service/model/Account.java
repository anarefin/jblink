package com.jblink.ledger.service.model;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * An account as clients see it (01 §3.7): the general ledger shown as {@code general_ledger_id}.
 * {@code balance}, {@code identity} and {@code ledger} are embedded only when asked for.
 */
public record Account(
    String accountId,
    String name,
    String number,
    String bankName,
    String currency,
    String balanceId,
    String identityId,
    String ledgerId,
    Instant createdAt,
    Map<String, Object> metaData,
    @Nullable Balance balance,
    @Nullable Identity identity,
    @Nullable Ledger ledger) {

  public Account {
    metaData = Collections.unmodifiableMap(new LinkedHashMap<>(metaData));
  }

  /** This account with the given embedded entities. */
  public Account embedding(
      @Nullable Balance withBalance, @Nullable Identity withIdentity, @Nullable Ledger withLedger) {
    return new Account(
        accountId,
        name,
        number,
        bankName,
        currency,
        balanceId,
        identityId,
        ledgerId,
        createdAt,
        metaData,
        withBalance,
        withIdentity,
        withLedger);
  }
}
