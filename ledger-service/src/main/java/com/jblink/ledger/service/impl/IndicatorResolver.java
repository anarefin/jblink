package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.exception.ConflictException;
import com.jblink.ledger.common.exception.NotFoundException;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.domain.GeneralLedgerIds;
import com.jblink.ledger.service.model.NewBalance;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 03 §3 step 3 (Jblink {@code getOrCreateBalanceByIndicator}, {@code balance.go:189}): an {@code
 * @indicator} is looked up by (tenant, indicator, currency) and, if absent, created in the general
 * ledger with the transaction's currency and precision (D-15). Creation is race-safe: each step
 * runs in its own database transaction, and a loser of the {@code uq_indicator_currency} race
 * re-reads the winner's balance. It runs before the balance lock, which is keyed by balance id.
 */
@Component
public class IndicatorResolver {

  private final BalanceService balances;

  public IndicatorResolver(BalanceService balances) {
    this.balances = balances;
  }

  public static boolean isIndicator(String identifier) {
    return identifier.startsWith("@");
  }

  /** The balance id for {@code identifier}: itself, or the indicator's balance. */
  public String resolve(String identifier, String currency, long precision) {
    if (!isIndicator(identifier)) {
      return identifier;
    }
    try {
      return balances.getByIndicator(identifier, currency).balanceId();
    } catch (NotFoundException absent) {
      try {
        return balances
            .create(
                new NewBalance(
                    GeneralLedgerIds.PUBLIC_ID,
                    currency,
                    null,
                    precision,
                    identifier,
                    false,
                    "FIFO",
                    Map.of()))
            .balanceId();
      } catch (ConflictException lostTheRace) {
        return balances.getByIndicator(identifier, currency).balanceId();
      }
    }
  }
}
