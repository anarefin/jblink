package com.jblink.ledger.service.impl;

import com.jblink.ledger.persistence.config.AdminDatabase;
import com.jblink.ledger.persistence.entity.OutboxEventRow;
import com.jblink.ledger.persistence.repository.OutboxRelayRepository;
import com.jblink.ledger.service.OutboxService;
import com.jblink.ledger.service.outbox.OutboxEvent;
import com.jblink.ledger.service.outbox.OutboxEventType;
import java.time.Clock;
import java.time.Duration;
import java.util.Collection;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** {@link OutboxService} as {@code ledger_admin} (BYPASSRLS): the relay serves every tenant. */
@Service
@Transactional(AdminDatabase.TRANSACTION_MANAGER)
public class OutboxServiceImpl implements OutboxService {

  private final OutboxRelayRepository outbox;
  private final Clock clock;

  public OutboxServiceImpl(OutboxRelayRepository outbox, Clock clock) {
    this.outbox = outbox;
    this.clock = clock;
  }

  @Override
  public List<OutboxEvent> claimDue(Set<OutboxEventType> types, int limit, Duration lease) {
    return outbox.claimDue(names(types), limit, lease).stream()
        .map(OutboxServiceImpl::toEvent)
        .toList();
  }

  @Override
  public List<OutboxEvent> claim(Collection<Long> ids, Set<OutboxEventType> types, Duration lease) {
    return outbox.claimIds(ids, names(types), lease).stream()
        .map(OutboxServiceImpl::toEvent)
        .toList();
  }

  @Override
  public void completed(long id) {
    outbox.complete(id);
  }

  @Override
  public void defer(long id, String reason, Duration backoff) {
    outbox.defer(id, reason, backoff);
  }

  @Override
  public void retryLater(long id, String error, Duration backoff) {
    outbox.retryLater(id, error, backoff);
  }

  @Override
  public void failed(long id, String error) {
    outbox.fail(id, error);
  }

  @Override
  public void release(Collection<Long> ids) {
    outbox.release(ids);
  }

  @Override
  public int purgeCompleted(Duration retention, int limit) {
    return outbox.purgeCompletedBefore(clock.instant().minus(retention), limit);
  }

  @Override
  @Transactional(value = AdminDatabase.TRANSACTION_MANAGER, readOnly = true)
  public Map<OutboxEventType, Long> undelivered() {
    Map<OutboxEventType, Long> result = new EnumMap<>(OutboxEventType.class);
    outbox.countUndelivered().forEach((type, n) -> result.put(OutboxEventType.valueOf(type), n));
    return result;
  }

  private static List<String> names(Set<OutboxEventType> types) {
    return types.stream().map(Enum::name).sorted().toList();
  }

  private static OutboxEvent toEvent(OutboxEventRow row) {
    return new OutboxEvent(
        row.id(),
        row.tenantId(),
        OutboxEventType.valueOf(row.eventType()),
        row.aggregateType(),
        row.aggregateId(),
        row.dedupKey(),
        row.payload(),
        row.attempts(),
        row.maxAttempts(),
        row.createdAt());
  }
}
