package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.UnauthorizedException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.persistence.repository.OutboxEventRepository;
import com.jblink.ledger.service.config.OutboxProperties;
import com.jblink.ledger.service.model.InflightTimer;
import com.jblink.ledger.service.outbox.OutboxEventType;
import com.jblink.ledger.service.outbox.OutboxEventsWritten;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Records the timers of a hold in the transaction that writes it (03 §7 IF-11, 04 §5; ticket 21):
 * one {@code INFLIGHT_TIMER} outbox event per date, deduplicated on the task id, so a timer is
 * scheduled if and only if its hold commits (D-2, CG-5). After commit the fast path, else the
 * relay, hands it to the {@link com.jblink.ledger.service.InflightTimerScheduler}.
 *
 * <p>Every INFLIGHT row gets its own timers: a sync hold, a queued hold's queue copy (written by
 * the worker, so the timer never fires before the money is held) and each split leg.
 */
@Component
@Transactional(propagation = Propagation.MANDATORY)
public class InflightTimerRecorder {

  static final String AGGREGATE = "inflight_timer";

  private final OutboxEventRepository outbox;
  private final OutboxProperties properties;
  private final ApplicationEventPublisher events;

  public InflightTimerRecorder(
      OutboxEventRepository outbox, OutboxProperties properties, ApplicationEventPublisher events) {
    this.outbox = outbox;
    this.properties = properties;
    this.events = events;
  }

  /** Writes the timer events of {@code row} if it is an INFLIGHT row with a timer date. */
  public void record(PreparedTransaction row) {
    if (row.status() != TransactionStatus.INFLIGHT
        || (row.inflightExpiryDate() == null && row.inflightCommitDate() == null)) {
      return;
    }
    String tenant =
        TenantContext.current()
            .orElseThrow(() ->
                new UnauthorizedException(ErrorCode.AUTH_MISSING_PRINCIPAL, "no tenant bound"));
    List<Long> ids = new ArrayList<>(2);
    for (InflightTimer timer :
        InflightTimer.of(
            tenant, row.transactionId(), row.inflightExpiryDate(), row.inflightCommitDate())) {
      Map<String, Object> payload = new LinkedHashMap<>(timer.toFields());
      ids.add(
          outbox.insert(
              OutboxEventType.INFLIGHT_TIMER.name(),
              AGGREGATE,
              timer.taskId(),
              timer.taskId(),
              payload,
              properties.maxAttempts()));
    }
    events.publishEvent(new OutboxEventsWritten(ids));
  }
}
