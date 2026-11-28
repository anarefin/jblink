package com.jblink.ledger.service;

import com.jblink.ledger.common.filter.FilterQuery;
import com.jblink.ledger.service.model.Account;
import com.jblink.ledger.service.model.FilteredPage;
import com.jblink.ledger.service.model.NewAccount;
import java.util.Set;

/**
 * Accounts of the bound tenant (05 §8, 08 §8), a port of Jblink {@code account.go} with D-7: the
 * balance is looked up only when {@code balance_id} is given; otherwise a new balance is created
 * with the account, in the same database transaction.
 */
public interface AccountService {

  /** What {@link #get} can embed ({@code include=balance,identity,ledger}). */
  enum Include {
    BALANCE,
    IDENTITY,
    LEDGER
  }

  /**
   * Creates an account {@code acc_<uuidv7>}. With a {@code balanceId} the balance's ledger,
   * identity (when it has one) and currency override the request; without it a balance is created
   * first ({@code balance.created}). The name defaults to the identity's {@code organization_name},
   * else {@code first_name + " " + last_name}. A missing number or bank name comes from the
   * generator, which is called before the database transaction opens.
   *
   * @throws com.jblink.ledger.common.exception.NotFoundException {@code BAL_NOT_FOUND}, {@code
   *     IDT_NOT_FOUND} or {@code LGR_NOT_FOUND}
   * @throws com.jblink.ledger.common.exception.ValidationException {@code GEN_VALIDATION_ERROR}
   *     when there is no identity, or no number or bank name and no generator
   * @throws com.jblink.ledger.common.exception.ConflictException {@code ACC_DUPLICATE} when the
   *     tenant already has the number (D-10)
   * @throws com.jblink.ledger.common.exception.InternalErrorException {@code ACC_GENERATION_FAILED}
   *     when the generator fails or times out; nothing is created
   */
  Account create(NewAccount account);

  /**
   * One account, embedding what {@code include} names.
   *
   * @throws com.jblink.ledger.common.exception.NotFoundException {@code ACC_NOT_FOUND}
   */
  Account get(String accountId, Set<Include> include);

  /**
   * A filtered page (05 §13) over the accounts whitelist.
   *
   * @throws com.jblink.ledger.common.exception.FilterValidationException for a field outside it
   */
  FilteredPage<Account> list(FilterQuery query);
}
