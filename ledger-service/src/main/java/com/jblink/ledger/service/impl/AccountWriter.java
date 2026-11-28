package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.exception.ConflictException;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.common.util.IdGenerator;
import com.jblink.ledger.persistence.entity.AccountEntity;
import com.jblink.ledger.persistence.repository.AccountRepository;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.domain.GeneralLedgerIds;
import com.jblink.ledger.service.model.NewBalance;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * The single database transaction of an account creation (08 §8): the balance, when the account
 * needs a new one ({@code balance.created} comes from {@link BalanceService#create}, which joins
 * this transaction), then the account. A failure rolls both back.
 */
@Component
@Transactional
public class AccountWriter {

  static final String UQ_ACCOUNT_NUMBER = "uq_account_number";
  static final String DUPLICATE = "an account with this number already exists";

  /** An account resolved and ready to store; {@code balanceId} null means create one. */
  public record Resolved(
      @Nullable String balanceId,
      String ledgerId,
      String identityId,
      String currency,
      String name,
      String number,
      String bankName,
      Map<String, Object> metaData) {}

  private final AccountRepository accounts;
  private final BalanceService balances;
  private final IdGenerator ids;

  public AccountWriter(AccountRepository accounts, BalanceService balances, IdGenerator ids) {
    this.accounts = accounts;
    this.balances = balances;
    this.ids = ids;
  }

  public AccountEntity write(Resolved account) {
    String tenant = TenantContext.require();
    String balanceId = account.balanceId();
    if (balanceId == null) {
      balanceId =
          balances
              .create(
                  new NewBalance(
                      account.ledgerId(),
                      account.currency(),
                      account.identityId(),
                      null,
                      null,
                      false,
                      "FIFO",
                      Map.of()))
              .balanceId();
    }
    AccountEntity entity =
        new AccountEntity(
            ids.next("acc"),
            account.name(),
            account.number(),
            account.bankName(),
            account.currency(),
            GeneralLedgerIds.toStored(account.ledgerId(), tenant),
            account.identityId(),
            balanceId);
    entity.setMetaData(account.metaData());
    try {
      return accounts.saveAndFlush(entity);
    } catch (DataIntegrityViolationException e) {
      if (Constraints.violates(e, UQ_ACCOUNT_NUMBER)) {
        throw new ConflictException(ErrorCode.ACC_DUPLICATE, DUPLICATE, null, e);
      }
      throw e;
    }
  }
}
