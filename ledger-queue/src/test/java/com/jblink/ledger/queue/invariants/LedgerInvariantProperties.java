package com.jblink.ledger.queue.invariants;

import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.QueueTestApplication;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.service.QueuedTransactionProcessor;
import com.jblink.ledger.service.model.InflightAction;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.service.model.TransactionTask;
import com.jblink.ledger.testsupport.LedgerContainers;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Combinators;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.ShrinkingMode;
import net.jqwik.api.Tag;
import net.jqwik.api.constraints.IntRange;
import net.jqwik.api.constraints.LongRange;
import net.jqwik.api.lifecycle.AfterContainer;
import net.jqwik.api.lifecycle.BeforeContainer;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * Jledger 08 (Q16, spec Phase 2 item 4): random concurrent sequences of sync, queued, inflight
 * commit/void, bulk and reversal operations against {@code postgres:18} and {@code redis:8}, with
 * the real Redisson locks and partition worker, keep every ledger invariant ({@link
 * com.jblink.ledger.testsupport.InvariantChecker}). Tries are bounded so the suite stays fast.
 *
 * <p>jqwik has no Spring extension here, so the context is started once per container.
 */
@Tag("invariant")
class LedgerInvariantProperties {

  static final int ACCOUNTS = 4;
  static final long FUNDING = 500; // minor units per account
  static final int THREADS = 4;

  /**
   * The business refusals a random sequence is expected to hit: overspending a floor-0 account and
   * a balance lock held by a concurrent post (availability, not correctness). Anything else is a
   * bug and fails the property.
   */
  static final Set<ErrorCode> EXPECTED_REFUSALS =
      Set.of(ErrorCode.TXN_INSUFFICIENT_FUNDS, ErrorCode.GEN_RESOURCE_LOCKED);

  /** At most this share of operations may be refused, so a run can never pass vacuously. */
  static final double MAX_REFUSED_RATIO = 0.8;

  static ConfigurableApplicationContext ctx;

  @BeforeContainer
  static void startLedger() {
    ctx = startContext(Map.of());
  }

  @AfterContainer
  static void stopLedger() {
    if (ctx != null) {
      ctx.close();
    }
  }

  /** A queue-enabled ledger on the shared containers, with the worker on and fast timings. */
  static ConfigurableApplicationContext startContext(Map<String, Object> extra) {
    LedgerContainers.startAndMigrate();
    Map<String, Object> p = new java.util.HashMap<>();
    p.put("spring.flyway.enabled", "false");
    p.put("spring.datasource.url", LedgerContainers.jdbcUrl());
    p.put("spring.datasource.username", LedgerContainers.APP_USER);
    p.put("spring.datasource.password", LedgerContainers.APP_PASSWORD);
    p.put("spring.datasource.hikari.minimum-idle", "1");
    p.put("spring.datasource.hikari.maximum-pool-size", "16");
    p.put("ledger.datasource.admin.maximum-pool-size", "2");
    p.put("ledger.datasource.admin.username", LedgerContainers.ADMIN_USER);
    p.put("ledger.datasource.admin.password", LedgerContainers.ADMIN_PASSWORD);
    p.put("spring.data.redis.url", LedgerContainers.redisUrl());
    p.put("ledger.tenancy.master-key-bcrypt-cost", "4");
    p.put("ledger.queue.number-of-queues", "4");
    p.put("ledger.queue.worker.enabled", "true");
    p.put("ledger.queue.worker.rebalance-interval", "300ms");
    p.put("ledger.queue.worker.visibility-timeout", "2s");
    p.put("ledger.queue.worker.poll-timeout", "200ms");
    p.put("ledger.queue.worker.shutdown-timeout", "5s");
    p.put("ledger.queue.retry-base-delay", "100ms");
    p.put("ledger.queue.retry-max-delay", "500ms");
    p.put("ledger.outbox.poll-interval", "100ms");
    p.putAll(extra);
    return new SpringApplicationBuilder(QueueTestApplication.class)
        .web(WebApplicationType.NONE)
        .properties(p)
        .run();
  }

  // ---- the operations --------------------------------------------------------------------

  /** One step a client can take; each runs to completion on one thread. */
  sealed interface Op {
    void run(LedgerScenario s);
  }

  record Sync(int from, int to, long amount) implements Op {
    public void run(LedgerScenario s) {
      s.sync(s.accounts.get(from), s.accounts.get(to), amount, false);
    }
  }

  record Queued(int from, int to, long amount) implements Op {
    public void run(LedgerScenario s) {
      s.queued(s.accounts.get(from), s.accounts.get(to), amount);
    }
  }

  /** A hold, then an optional partial commit, then either a full commit or a void. */
  record Hold(int from, int to, long amount, long partial, boolean thenVoid) implements Op {
    public void run(LedgerScenario s) {
      Transaction hold = s.hold(s.accounts.get(from), s.accounts.get(to), amount);
      if (partial > 0 && partial < amount) {
        s.settle(hold.transactionId(), InflightAction.COMMIT, partial, null);
      }
      s.settle(
          hold.transactionId(), thenVoid ? InflightAction.VOID : InflightAction.COMMIT, null, null);
    }
  }

  record Bulk(List<long[]> legs, boolean atomic) implements Op {
    public void run(LedgerScenario s) {
      s.bulk(legs, atomic);
    }

    @Override
    public String toString() {
      return "Bulk["
          + legs.stream().map(java.util.Arrays::toString).toList()
          + ", atomic="
          + atomic
          + "]";
    }
  }

  /** A payout to the funding balance, then its linked reversal. */
  record ReversedPayout(int from, long amount) implements Op {
    public void run(LedgerScenario s) {
      Transaction payout = s.sync(s.accounts.get(from), s.world, amount, false);
      s.reverse(payout.transactionId());
    }
  }

  @Provide
  Arbitrary<List<Op>> operations() {
    Arbitrary<Integer> account = Arbitraries.integers().between(0, ACCOUNTS - 1);
    // Two different accounts: the same source and destination is refused up front (TXN-2).
    Arbitrary<int[]> pair =
        Combinators.combine(account, Arbitraries.integers().between(1, ACCOUNTS - 1))
            .as((from, step) -> new int[] {from, (from + step) % ACCOUNTS});
    Arbitrary<Long> amount = Arbitraries.longs().between(1, 600);
    Arbitrary<Op> sync = Combinators.combine(pair, amount).as((p, a) -> new Sync(p[0], p[1], a));
    Arbitrary<Op> queued =
        Combinators.combine(pair, amount).as((p, a) -> new Queued(p[0], p[1], a));
    Arbitrary<Op> hold =
        Combinators.combine(
                pair, amount, Arbitraries.longs().between(0, 600), Arbitraries.of(true, false))
            .as((p, a, partial, thenVoid) -> new Hold(p[0], p[1], a, partial, thenVoid));
    Arbitrary<long[]> leg =
        Combinators.combine(pair, amount).as((p, a) -> new long[] {p[0], p[1], a});
    Arbitrary<Op> bulk =
        Combinators.combine(leg.list().ofMinSize(1).ofMaxSize(3), Arbitraries.of(true, false))
            .as(Bulk::new);
    Arbitrary<Op> reversal = Combinators.combine(account, amount).as(ReversedPayout::new);
    return Arbitraries.oneOf(sync, queued, hold, bulk, reversal).list().ofMinSize(8).ofMaxSize(32);
  }

  @Property(tries = 10, shrinking = ShrinkingMode.OFF)
  void randomConcurrentOperationsKeepEveryInvariant(@ForAll("operations") List<Op> ops)
      throws Exception {
    LedgerScenario s = new LedgerScenario(ctx, "invariants", ACCOUNTS, FUNDING);
    AtomicInteger refused = new AtomicInteger();
    List<List<Op>> lanes = new ArrayList<>();
    for (int t = 0; t < THREADS; t++) {
      lanes.add(new ArrayList<>());
    }
    for (int i = 0; i < ops.size(); i++) {
      lanes.get(i % THREADS).add(ops.get(i));
    }
    try (ExecutorService pool = Executors.newFixedThreadPool(THREADS)) {
      List<Future<?>> done = new ArrayList<>();
      for (List<Op> lane : lanes) {
        done.add(
            pool.submit(() -> {
              for (Op op : lane) {
                try {
                  op.run(s);
                } catch (LedgerException e) {
                  // Expected refusals cost availability only; correctness is what the invariants
                  // check. Any other error is rethrown and fails the property.
                  if (!EXPECTED_REFUSALS.contains(e.code())) {
                    throw new AssertionError(op + " failed unexpectedly: " + e.code(), e);
                  }
                  refused.incrementAndGet();
                }
              }
            }));
      }
      for (Future<?> f : done) {
        f.get();
      }
    }
    s.awaitQueuesDrained(Duration.ofSeconds(60));

    assertThat((double) refused.get() / ops.size())
        .as("refused %d of %d operations", refused.get(), ops.size())
        .isLessThanOrEqualTo(MAX_REFUSED_RATIO);
    s.checker().assertHolds();
  }

  // ---- replay ----------------------------------------------------------------------------

  enum Message {
    SYNC_TRANSFER,
    QUEUED_TRANSFER,
    INFLIGHT_COMMIT,
    INFLIGHT_VOID,
    REVERSAL
  }

  // Spec Phase 2 item 4: an accepted message replayed N times (the same reference, or the same
  // stream entry delivered again) leaves the ledger exactly as replaying it once.
  @Property(tries = 10, shrinking = ShrinkingMode.OFF)
  void replayingAnAcceptedMessageNTimesEqualsReplayingItOnce(
      @ForAll Message message,
      @ForAll @LongRange(min = 1, max = 400) long amount,
      @ForAll @IntRange(min = 2, max = 5) int times) {
    LedgerScenario s = new LedgerScenario(ctx, "replay", 2, FUNDING);
    String a = s.accounts.get(0);
    String b = s.accounts.get(1);
    Runnable once =
        switch (message) {
          case SYNC_TRANSFER -> {
            NewTransaction request = LedgerScenario.txn(a, b, amount, false, true, false);
            yield () -> s.record(request);
          }
          case QUEUED_TRANSFER -> {
            NewTransaction request = LedgerScenario.txn(a, b, amount, false, false, false);
            QueuedTransactionProcessor processor = ctx.getBean(QueuedTransactionProcessor.class);
            yield () -> {
              Transaction parent = s.record(request);
              s.awaitQueuesDrained(Duration.ofSeconds(30));
              // The same stream entry again: the task points at the same queue copy.
              processor.process(
                  new TransactionTask(
                      s.tenant,
                      s.copyOf(parent.transactionId()),
                      parent.transactionId(),
                      Instant.now(),
                      0,
                      null));
            };
          }
          case INFLIGHT_COMMIT, INFLIGHT_VOID -> {
            Transaction hold = s.hold(a, b, amount);
            String reference = "ref_" + UUID.randomUUID();
            InflightAction action =
                message == Message.INFLIGHT_COMMIT ? InflightAction.COMMIT : InflightAction.VOID;
            yield () -> s.settle(hold.transactionId(), action, null, reference);
          }
          case REVERSAL -> {
            Transaction payout = s.sync(a, s.world, amount, false);
            yield () -> s.reverse(payout.transactionId());
          }
        };

    // The first delivery must be accepted, or the replays below would compare nothing.
    once.run();
    List<String> afterOnce = s.state();
    for (int i = 1; i < times; i++) {
      attempt(once);
    }

    assertThat(s.state()).containsExactlyElementsOf(afterOnce);
    s.checker().assertHolds();
  }

  /**
   * A replay may be answered with the original or refused as a duplicate (a 409 such as {@code
   * TXN_ALREADY_REVERSED} or {@code TXN_DUPLICATE_REFERENCE}); any other error fails the property.
   */
  private static void attempt(Runnable message) {
    try {
      message.run();
    } catch (LedgerException duplicate) {
      if (duplicate.code().status() != 409) {
        throw duplicate;
      }
    }
  }
}
