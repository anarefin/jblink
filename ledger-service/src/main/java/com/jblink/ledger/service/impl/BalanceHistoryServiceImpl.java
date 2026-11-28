package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.NotFoundException;
import com.jblink.ledger.persistence.entity.BalanceEntity;
import com.jblink.ledger.persistence.repository.BalanceRepository;
import com.jblink.ledger.persistence.repository.BalanceSnapshotRepository;
import com.jblink.ledger.persistence.repository.BalanceSnapshotRepository.Delta;
import com.jblink.ledger.persistence.repository.BalanceSnapshotRepository.StartPoint;
import com.jblink.ledger.service.BalanceHistoryService;
import com.jblink.ledger.service.model.BalanceAtTime;
import java.math.BigInteger;
import java.time.Instant;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 03 §12 (port of Jblink {@code database/balance.go:1640-1800}): one READ ONLY, REPEATABLE READ
 * transaction with a 30 s timeout under the caller's tenant, so the snapshot and the replayed rows
 * come from one database snapshot.
 */
@Service
public class BalanceHistoryServiceImpl implements BalanceHistoryService {

  /** 03 §12: the history read gives up after 30 s. */
  static final int TIMEOUT_SECONDS = 30;

  private static final StartPoint ZERO = new StartPoint(BigInteger.ZERO, BigInteger.ZERO, 0);

  private final BalanceRepository balances;
  private final BalanceSnapshotRepository snapshots;

  public BalanceHistoryServiceImpl(
      BalanceRepository balances, BalanceSnapshotRepository snapshots) {
    this.balances = balances;
    this.snapshots = snapshots;
  }

  @Override
  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, timeout = TIMEOUT_SECONDS)
  public BalanceAtTime balanceAt(String balanceId, Instant timestamp, boolean fromSource) {
    BalanceEntity balance =
        balances
            .findByBalanceId(balanceId)
            .orElseThrow(
                () -> new NotFoundException(ErrorCode.BAL_NOT_FOUND, BalanceServiceImpl.NOT_FOUND));
    Optional<StartPoint> snapshot =
        fromSource ? Optional.empty() : snapshots.latestUsable(balanceId, timestamp);
    StartPoint start = snapshot.orElse(ZERO);
    Delta delta = snapshots.replay(balanceId, start.lastTxSeq(), timestamp);
    return new BalanceAtTime(
        balanceId,
        balance.getCurrency(),
        start.creditBalance().add(delta.credit()),
        start.debitBalance().add(delta.debit()),
        timestamp,
        fromSource);
  }
}
