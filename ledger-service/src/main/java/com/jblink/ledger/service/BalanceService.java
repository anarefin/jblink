package com.jblink.ledger.service;

import com.jblink.ledger.common.filter.FilterQuery;
import com.jblink.ledger.service.model.Balance;
import com.jblink.ledger.service.model.FilteredPage;
import com.jblink.ledger.service.model.NewBalance;

/**
 * Balances of the bound tenant (05 §3, 01 §3.2), a port of Jblink {@code balance.go}. Ledger ids
 * are translated at this boundary like {@link LedgerService}'s (02 §2.2).
 */
public interface BalanceService {

  /**
   * Creates an empty balance (every sum 0, version 1) with a new {@code bln_<uuidv7>} id.
   *
   * @throws com.jblink.ledger.common.exception.ValidationException {@code GEN_BAD_REQUEST} for a
   *     ledger the tenant does not have; {@code BAL_VALIDATION_ERROR} for an indicator outside the
   *     general ledger
   * @throws com.jblink.ledger.common.exception.ConflictException {@code GEN_CONFLICT} when the
   *     tenant already has a balance with that indicator and currency (D-10)
   */
  Balance create(NewBalance balance);

  /**
   * One balance, embedding its ledger when {@code includeLedger}.
   *
   * @throws com.jblink.ledger.common.exception.NotFoundException {@code BAL_NOT_FOUND}
   */
  Balance get(String balanceId, boolean includeLedger);

  /**
   * The tenant's general-ledger balance with this indicator (such as {@code @World}) and currency.
   *
   * @throws com.jblink.ledger.common.exception.NotFoundException {@code BAL_NOT_FOUND}
   */
  Balance getByIndicator(String indicator, String currency);

  /**
   * A filtered page (05 §13).
   *
   * @throws com.jblink.ledger.common.exception.FilterValidationException for a field outside the
   *     balance whitelist
   */
  FilteredPage<Balance> list(FilterQuery query);

  /**
   * Links the balance to an identity of the tenant (05 §3 {@code PUT /balances/{id}/identity};
   * Jblink {@code UpdateBalanceIdentity}). The identity is checked first, then the balance.
   *
   * @throws com.jblink.ledger.common.exception.NotFoundException {@code IDT_NOT_FOUND}, {@code
   *     BAL_NOT_FOUND}
   */
  void updateIdentity(String balanceId, String identityId);
}
