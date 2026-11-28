package com.jblink.ledger.service.outbox;

import com.jblink.ledger.service.config.OutboxProperties;
import java.util.concurrent.Semaphore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * 04 §3.2 step 2: after the writing transaction commits, try to deliver its events at once. The
 * delivery runs on its own virtual thread so a slow or unreachable Redis never delays the response
 * (the row is already durable, CG-5). At most {@code ledger.outbox.fast-path-concurrency}
 * deliveries run at once; past that, and whenever a delivery fails, the relay picks the events up
 * on its next poll. A rolled-back transaction publishes nothing.
 */
@Component
public class OutboxFastPath {

  private static final Logger log = LoggerFactory.getLogger(OutboxFastPath.class);

  private final OutboxRelay relay;
  private final Semaphore permits;

  public OutboxFastPath(OutboxRelay relay, OutboxProperties properties) {
    this.relay = relay;
    this.permits = new Semaphore(properties.fastPathConcurrency());
  }

  @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
  public void afterCommit(OutboxEventsWritten written) {
    if (!permits.tryAcquire()) {
      return;
    }
    Thread.ofVirtual()
        .name("outbox-fast-path")
        .start(() -> {
          try {
            relay.deliver(written.ids());
          } catch (RuntimeException e) {
            log.warn("outbox fast path failed; the relay will deliver: {}", e.toString());
          } finally {
            permits.release();
          }
        });
  }
}
