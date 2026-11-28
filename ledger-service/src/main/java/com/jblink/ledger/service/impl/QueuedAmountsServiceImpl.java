package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.NotFoundException;
import com.jblink.ledger.persistence.repository.BalanceRepository;
import com.jblink.ledger.service.QueuedAmountsService;
import com.jblink.ledger.service.model.QueuedAmounts;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** {@link QueuedAmountsService} under RLS in a read-only transaction. */
@Service
@Transactional(readOnly = true)
public class QueuedAmountsServiceImpl implements QueuedAmountsService {

  private final BalanceRepository balances;
  private final QueuedDebits queuedDebits;

  public QueuedAmountsServiceImpl(BalanceRepository balances, QueuedDebits queuedDebits) {
    this.balances = balances;
    this.queuedDebits = queuedDebits;
  }

  @Override
  public QueuedAmounts queuedAmounts(String balanceId) {
    if (balances.findByBalanceId(balanceId).isEmpty()) {
      throw new NotFoundException(ErrorCode.BAL_NOT_FOUND, BalanceServiceImpl.NOT_FOUND);
    }
    return queuedDebits.amounts(balanceId);
  }
}
