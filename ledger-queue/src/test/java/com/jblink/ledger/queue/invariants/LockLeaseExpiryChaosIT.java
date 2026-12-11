package com.jblink.ledger.queue.invariants;

import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.QueueTestApplication;
import com.jblink.ledger.service.model.InflightAction;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

/**
 * Jledger 08 chaos (spec Phase 2 item 5): every balance lock lease expires while its post is still
 * in flight (a 1 ms lease, far shorter than any post), so concurrent posts on one balance are not
 * serialized by Redis at all. The version-checked updates and the Postgres floor still keep every
 * invariant: the source is never overdrawn and no money is created.
 */
@Tag("chaos")
@SpringBootTest(
    classes = QueueTestApplication.class,
    properties = {
      "spring.flyway.enabled=false",
      "ledger.tenancy.master-key-bcrypt-cost=4",
      "ledger.transaction.lock-duration=1ms"
    })
@Import({LedgerContainersConfiguration.class, LockLeaseExpiryChaosIT.Meters.class})
class LockLeaseExpiryChaosIT {

  static final String RELEASE_LOST = "ledger.lock.release.lost.total";

  @TestConfiguration(proxyBeanMethods = false)
  static class Meters {
    @Bean
    MeterRegistry meterRegistry() {
      return new SimpleMeterRegistry();
    }
  }

  @Autowired ApplicationContext ctx;
  @Autowired MeterRegistry meters;

  @Test
  void postsWhoseLockLeaseExpiredMidFlightNeverBreakTheInvariants() throws Exception {
    LedgerScenario s = new LedgerScenario(ctx, "lease-expiry", 4, 0);
    String source = s.accounts.getFirst();
    s.sync(s.world, source, 1_000, true);
    double lostBefore = lost();
    AtomicInteger debited = new AtomicInteger();

    try (ExecutorService pool = Executors.newFixedThreadPool(8)) {
      List<Future<?>> done = new ArrayList<>();
      for (int i = 0; i < 48; i++) {
        String to = s.accounts.get(1 + i % 3);
        boolean hold = i % 4 == 0;
        done.add(
            pool.submit(() -> {
              try {
                if (hold) {
                  Transaction held = s.hold(source, to, 100);
                  debited.incrementAndGet();
                  s.settle(held.transactionId(), InflightAction.COMMIT, 40L, null);
                  s.settle(held.transactionId(), InflightAction.VOID, null, null);
                } else {
                  s.sync(source, to, 100, false);
                  debited.incrementAndGet();
                }
              } catch (RuntimeException refused) {
                // insufficient funds or a version conflict: availability, not correctness
              }
            }));
      }
      for (Future<?> f : done) {
        f.get();
      }
    }

    assertThat(lost()).as("leases expired while posts were in flight").isGreaterThan(lostBefore);
    // 1 000 funds at most ten debits of 100 (holds return 60 each, which may fund more).
    assertThat(debited.get()).isPositive();
    s.checker().assertHolds();
  }

  private double lost() {
    Counter counter = meters.find(RELEASE_LOST).counter();
    return counter == null ? 0 : counter.count();
  }
}
