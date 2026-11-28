package com.jblink.ledger.service;

import com.jblink.ledger.common.filter.FilterQuery;
import com.jblink.ledger.service.model.FilteredPage;
import com.jblink.ledger.service.model.Ledger;
import com.jblink.ledger.service.model.NewLedger;

/**
 * Ledgers of the bound tenant (05 §2), a port of Jblink {@code ledger.go}. A request may name the
 * tenant's general ledger as {@code general_ledger_id}, and every returned ledger shows it so (02
 * §2.2).
 */
public interface LedgerService {

  /** Creates a ledger with a new {@code ldg_<uuidv7>} id; the database sets {@code created_at}. */
  Ledger create(NewLedger ledger);

  /**
   * One ledger.
   *
   * @throws com.jblink.ledger.common.exception.NotFoundException {@code LGR_NOT_FOUND}
   */
  Ledger get(String ledgerId);

  /**
   * Changes only the name.
   *
   * @throws com.jblink.ledger.common.exception.NotFoundException {@code LGR_NOT_FOUND}
   */
  Ledger rename(String ledgerId, String name);

  /**
   * A filtered page (05 §13).
   *
   * @throws com.jblink.ledger.common.exception.FilterValidationException for a field outside the
   *     ledger whitelist
   */
  FilteredPage<Ledger> list(FilterQuery query);
}
