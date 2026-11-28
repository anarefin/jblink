package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.common.exception.NotFoundException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.QueuedTransactionProcessor;
import com.jblink.ledger.service.QueuedTransactionRejecter;
import com.jblink.ledger.service.SiblingFailurePolicy;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.TransactionQueryService;
import com.jblink.ledger.service.TransactionService;
import com.jblink.ledger.service.model.Balance;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.NewTenant;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.service.model.TaskOutcome;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.service.model.TransactionTask;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

/**
 * Fixtures of the coalescing ITs (ticket 19): a tenant per test, USD balances at precision 100,
 * queued transfers, tasks processed as a partition consumer would, and a stand-in for ticket 15's
 * failure policy (an insufficient-funds or validation failure is rejected, anything else left).
 */
abstract class CoalescingSupport {

  @Autowired QueuedTransactionProcessor processor;
  @Autowired QueuedTransactionRejecter rejecter;
  @Autowired TransactionService transactions;
  @Autowired TransactionQueryService queries;
  @Autowired BalanceService balances;
  @Autowired LedgerService ledgers;
  @Autowired TenantService tenants;
  @Autowired TestSiblingPolicy siblingPolicy;

  String tenant;
  String ledger;

  /** Rejects what ticket 15 rejects on a first try (400s), or leaves everything queued. */
  static final class TestSiblingPolicy implements SiblingFailurePolicy {
    volatile boolean leaveQueued;

    @Override
    public @Nullable Rejection onSiblingFailure(String tenantId, RuntimeException failure) {
      if (!leaveQueued && failure instanceof LedgerException le && le.code().status() == 400) {
        return new Rejection(le.getMessage(), "test");
      }
      return null;
    }
  }

  @TestConfiguration(proxyBeanMethods = false)
  static class Policy {
    @Bean
    TestSiblingPolicy testSiblingPolicy() {
      return new TestSiblingPolicy();
    }

    /** Completes the ENQUEUE events (tasks are processed directly), so none stay pending. */
    @Bean
    com.jblink.ledger.service.outbox.OutboxDispatcher discardingEnqueueDispatcher() {
      return new com.jblink.ledger.service.outbox.OutboxDispatcher() {
        @Override
        public com.jblink.ledger.service.outbox.OutboxEventType type() {
          return com.jblink.ledger.service.outbox.OutboxEventType.ENQUEUE;
        }

        @Override
        public void dispatch(com.jblink.ledger.service.outbox.OutboxEvent event) {}
      };
    }

    @Bean
    io.micrometer.core.instrument.MeterRegistry meterRegistry() {
      return new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
    }
  }

  void tenant(Map<String, Object> settings) {
    siblingPolicy.leaveQueued = false;
    tenant =
        tenants
            .create(new NewTenant("coalesce", null, null, null, Map.of(), settings))
            .tenant()
            .tenantId();
    ledger = as(() -> ledgers.create(new NewLedger("ops", Map.of()))).ledgerId();
  }

  /** Processes the task of {@code parent} (a fresh copy id, as accepted). */
  TaskOutcome process(Transaction parent) {
    return processor.process(task(parent));
  }

  TransactionTask task(Transaction parent) {
    return new TransactionTask(
        tenant, "txn_" + UUID.randomUUID(), parent.transactionId(), Instant.now(), 0, null);
  }

  /**
   * {@link #process} followed by what ticket 15's policy does with a first failure that it rejects
   * (insufficient funds, validation); returns the final outcome kind.
   */
  TaskOutcome.Kind settle(Transaction parent) {
    TransactionTask task = task(parent);
    TaskOutcome outcome = processor.process(task);
    if (outcome.kind() == TaskOutcome.Kind.FAILED
        && outcome.failure() instanceof LedgerException le
        && le.code().status() == 400) {
      rejecter.reject(task, le.getMessage(), "test");
    }
    return outcome.kind();
  }

  Transaction queue(Txn t) {
    return as(() -> transactions.record(t.build()));
  }

  Transaction byReference(String reference) {
    return as(() -> queries.getByReference(reference));
  }

  @Nullable TransactionStatus copyStatus(Transaction parent) {
    try {
      return byReference(parent.reference() + "_q").status();
    } catch (NotFoundException e) {
      return null;
    }
  }

  BigInteger balanceOf(String id) {
    return get(id).balance();
  }

  Balance get(String id) {
    return as(() -> balances.get(id, false));
  }

  String balance() {
    return balance("USD");
  }

  String balance(String currency) {
    return as(() ->
            balances.create(
                new NewBalance(ledger, currency, null, 100L, null, false, "FIFO", Map.of())))
        .balanceId();
  }

  String funded(String amount) {
    String id = balance();
    as(() -> transactions.record(txn(amount, "@World", id).sync().allowOverdraft().build()));
    return id;
  }

  <T> T as(Supplier<T> work) {
    return TenantContext.callAs(tenant, work::get);
  }

  static boolean insufficientFunds(TaskOutcome outcome) {
    return outcome.failure() instanceof LedgerException le
        && le.code() == ErrorCode.TXN_INSUFFICIENT_FUNDS;
  }

  static Txn txn(String amount, String source, String destination) {
    return new Txn(amount, source, destination);
  }

  /** A transfer at precision 100, queued unless {@link #sync()}. */
  static final class Txn {
    private final String amount;
    private final String source;
    private final String destination;
    private String reference = "ref_" + UUID.randomUUID();
    private String currency = "USD";
    private boolean skipQueue;
    private boolean allowOverdraft;
    private boolean atomic;
    private boolean inflight;
    private @Nullable Instant expiresAt;
    private Map<String, Object> metaData = Map.of();

    Txn(String amount, String source, String destination) {
      this.amount = amount;
      this.source = source;
      this.destination = destination;
    }

    Txn sync() {
      skipQueue = true;
      return this;
    }

    Txn allowOverdraft() {
      allowOverdraft = true;
      return this;
    }

    Txn atomic() {
      atomic = true;
      return this;
    }

    Txn inflight() {
      inflight = true;
      return this;
    }

    Txn expiresAt(Instant value) {
      expiresAt = value;
      return this;
    }

    Txn currency(String value) {
      currency = value;
      return this;
    }

    Txn reference(String value) {
      reference = value;
      return this;
    }

    Txn metaData(Map<String, Object> value) {
      metaData = value;
      return this;
    }

    NewTransaction build() {
      return new NewTransaction(
          new BigDecimal(amount),
          null,
          100,
          reference,
          "coalesce",
          currency,
          source,
          destination,
          allowOverdraft,
          BigDecimal.ZERO,
          inflight,
          atomic,
          skipQueue,
          null,
          null,
          expiresAt,
          null,
          metaData);
    }
  }
}
