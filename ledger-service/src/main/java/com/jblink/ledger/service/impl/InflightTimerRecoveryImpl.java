package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.UnauthorizedException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.persistence.repository.InflightRepository;
import com.jblink.ledger.service.InflightTimerRecovery;
import com.jblink.ledger.service.InflightTimerScheduler;
import com.jblink.ledger.service.model.InflightTimer;
import java.time.Instant;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** {@link InflightTimerRecovery} from the timer date columns, under the bound tenant's RLS. */
@Service
@Transactional(readOnly = true)
public class InflightTimerRecoveryImpl implements InflightTimerRecovery {

  private final InflightRepository inflight;
  private final ObjectProvider<InflightTimerScheduler> scheduler;

  public InflightTimerRecoveryImpl(
      InflightRepository inflight, ObjectProvider<InflightTimerScheduler> scheduler) {
    this.inflight = inflight;
    this.scheduler = scheduler;
  }

  @Override
  public List<InflightTimer> overdue(Instant dueBy, int limit) {
    String tenant =
        TenantContext.current()
            .orElseThrow(() ->
                new UnauthorizedException(ErrorCode.AUTH_MISSING_PRINCIPAL, "no tenant bound"));
    return inflight.overdueTimers(dueBy, limit).stream()
        .flatMap(row ->
            InflightTimer.of(tenant, row.transactionId(), row.expiryDate(), row.commitDate())
                .stream())
        .filter(t -> !t.dueAt().isAfter(dueBy))
        .toList();
  }

  /** Reads in one read-only transaction; the scheduler call does not touch Postgres. */
  @Override
  public int requeueOverdue(Instant dueBy, int limit) {
    InflightTimerScheduler target = scheduler.getIfAvailable();
    if (target == null) {
      return 0;
    }
    List<InflightTimer> timers = overdue(dueBy, limit);
    timers.forEach(target::reschedule);
    return timers.size();
  }
}
