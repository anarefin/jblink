package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;

import com.jblink.ledger.ServiceTestApplication;
import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.persistence.repository.BalanceWriteRepository;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.InProcessBalanceLocker;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.TransactionService;
import com.jblink.ledger.service.model.Balance;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.NewTenant;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.service.model.Transaction;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * The sync ({@code skip_queue}) path against PostgreSQL (03 §3-§4, §6; D-1, D-15; BAL-4, TXN-4;
 * CG-1). Ports the sync scenarios of Jblink {@code transaction_core_coverage_test.go} and {@code
 * transaction_test.go} ({@code TestRecordTransaction*}).
 */
@SpringBootTest(
    classes = ServiceTestApplication.class,
    properties = {"spring.flyway.enabled=false", "ledger.tenancy.master-key-bcrypt-cost=4"})
@Import({LedgerContainersConfiguration.class, TransactionServiceIT.Meters.class})
class TransactionServiceIT {

  static final String GL = "general_ledger_id";

  @Autowired TransactionService transactions;
  @Autowired BalanceService balances;
  @Autowired LedgerService ledgers;
  @Autowired TenantService tenants;
  @Autowired InProcessBalanceLocker locker;
  @Autowired MeterRegistry meters;

  @TestConfiguration(proxyBeanMethods = false)
  static class Meters {
    @Bean
    MeterRegistry meterRegistry() {
      return new SimpleMeterRegistry();
    }
  }

  @MockitoSpyBean BalanceWriteRepository balanceWrites;

  String tenant;
  String ledger;

  @BeforeEach
  void tenant() {
    tenant = tenants.create(NewTenant.named("transactions", null)).tenant().tenantId();
    ledger = as(() -> ledgers.create(new NewLedger("ops", Map.of()))).ledgerId();
  }

  @AfterEach
  void unspy() {
    reset(balanceWrites);
  }

  // TestRecordTransaction (skip_queue): one APPLIED row, both balances moved and versioned.
  @Test
  void aSyncTransferIsAppliedToBothBalancesInOneStep() {
    String src = balance("USD", 100L);
    String dst = balance("USD", null);
    fund(src, "500");

    Transaction t = record(txn("100.25", src, dst).build());

    assertThat(t.status()).isEqualTo(TransactionStatus.APPLIED);
    assertThat(t.transactionId()).startsWith("txn_");
    assertThat(t.preciseAmount()).isEqualTo(BigInteger.valueOf(10025));
    assertThat(t.amountString()).isEqualTo("100.25");
    assertThat(t.precision()).isEqualTo(100);
    assertThat(t.source()).isEqualTo(src);
    assertThat(t.destination()).isEqualTo(dst);
    assertThat(t.skipQueue()).isTrue();
    assertThat(t.effectiveDate()).isEqualTo(t.createdAt());

    Balance source = get(src);
    assertThat(source.debitBalance()).isEqualTo(BigInteger.valueOf(10025));
    assertThat(source.balance()).isEqualTo(BigInteger.valueOf(50000 - 10025));
    assertThat(source.version()).isEqualTo(3);
    Balance destination = get(dst);
    assertThat(destination.creditBalance()).isEqualTo(BigInteger.valueOf(10025));
    assertThat(destination.balance()).isEqualTo(BigInteger.valueOf(10025));
    assertThat(destination.version()).isEqualTo(2);
    // D-15: an unset precision is fixed by the balance's first transaction.
    assertThat(destination.precision()).isEqualTo(100L);
  }

  // 03 §3 step 3, D-15: an unknown @indicator is created in the general ledger.
  @Test
  void anUnknownIndicatorIsCreatedWithTheTransactionsCurrencyAndPrecision() {
    String dst = balance("EUR", null);

    Transaction t = record(txn("10", "@World", dst).currency("EUR").allowOverdraft().build());

    Balance world = as(() -> balances.getByIndicator("@World", "EUR"));
    assertThat(t.source()).isEqualTo(world.balanceId());
    assertThat(world.ledgerId()).isEqualTo(GL);
    assertThat(world.precision()).isEqualTo(100L);
    assertThat(world.balance()).isEqualTo(BigInteger.valueOf(-1000));

    Transaction again = record(txn("1", "@World", dst).currency("EUR").allowOverdraft().build());
    assertThat(again.source()).isEqualTo(world.balanceId());
  }

  // D-1 / race safety: concurrent first uses of one indicator create exactly one balance.
  @Test
  void concurrentFirstUsesOfAnIndicatorShareOneBalance() throws Exception {
    List<String> destinations = new ArrayList<>();
    for (int i = 0; i < 8; i++) {
      destinations.add(balance("GBP", null));
    }
    List<Future<Transaction>> results = new ArrayList<>();
    try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
      for (String dst : destinations) {
        results.add(
            pool.submit(() ->
                TenantContext.callAs(
                    tenant,
                    () ->
                        transactions.record(
                            txn("1", "@Fees", dst).currency("GBP").allowOverdraft().build()))));
      }
    }
    String world = as(() -> balances.getByIndicator("@Fees", "GBP")).balanceId();
    for (Future<Transaction> r : results) {
      assertThat(r.get().source()).isEqualTo(world);
    }
    assertThat(get(world).balance()).isEqualTo(BigInteger.valueOf(-800));
  }

  // D-1.
  @Test
  void aCurrencyMismatchIsRejectedAndNothingMoves() {
    String src = balance("USD", null);
    String dst = balance("EUR", null);
    assertCode(
        () -> record(txn("1", src, dst).allowOverdraft().build()),
        ErrorCode.TXN_VALIDATION_ERROR,
        "currency mismatch");
    assertThat(get(src).version()).isEqualTo(1);
  }

  // D-15, ADR 0003.
  @Test
  void aPrecisionMismatchIsRejected() {
    String src = balance("USD", 1000L);
    String dst = balance("USD", null);
    assertCode(
        () -> record(txn("1", src, dst).allowOverdraft().build()),
        ErrorCode.TXN_VALIDATION_ERROR,
        "precision mismatch");
    assertThat(get(dst).precision()).isNull();
  }

  // TXN-4: under the lock an existing reference is refused before any balance is written; with
  // replay on (D-13) a different request under it is a mismatch.
  @Test
  void aDuplicateReferenceIsRefusedWithJblinksMessage() {
    String src = balance("USD", null);
    String dst = balance("USD", null);
    String reference = "ref_" + UUID.randomUUID();
    record(txn("1", src, dst).reference(reference).allowOverdraft().build());

    assertCode(
        () -> record(txn("2", dst, src).reference(reference).allowOverdraft().build()),
        ErrorCode.TXN_IDEMPOTENCY_MISMATCH,
        "reference " + reference + " has already been used");
    assertThat(get(dst).balance()).isEqualTo(BigInteger.valueOf(100));
  }

  // 03 §6; a failed request persists nothing, so its reference stays free.
  @Test
  void insufficientFundsPersistNothing() {
    String src = balance("USD", null);
    String dst = balance("USD", null);
    String reference = "ref_" + UUID.randomUUID();
    assertCode(
        () -> record(txn("1", src, dst).reference(reference).build()),
        ErrorCode.TXN_INSUFFICIENT_FUNDS,
        "insufficient funds in source balance");
    fund(src, "1");
    assertThat(record(txn("1", src, dst).reference(reference).build()).status())
        .isEqualTo(TransactionStatus.APPLIED);
  }

  // 04 §2: a lock timeout is 423 and persists nothing.
  @Test
  void aLockTimeoutIsResourceLockedAndPersistsNothing() {
    String src = balance("USD", null);
    String dst = balance("USD", null);
    double failedBefore = count("ledger.lock.failed.total");
    locker.refuseNext();

    assertCode(
        () -> record(txn("1", src, dst).allowOverdraft().build()),
        ErrorCode.GEN_RESOURCE_LOCKED,
        "failed to acquire");
    assertThat(get(src).version()).isEqualTo(1);
    assertThat(get(dst).version()).isEqualTo(1);
    assertThat(count("ledger.lock.failed.total")).isEqualTo(failedBefore + 1);
  }

  // BAL-4, CG-2: a version that moved under the lock is 409 and the whole write rolls back.
  @Test
  void aBalanceChangedUnderItsVersionCheckIsAConflictAndRollsBack() {
    String src = balance("USD", null);
    String dst = balance("USD", null);
    String second = src.compareTo(dst) < 0 ? dst : src;
    doAnswer(
            call -> {
              if (second.equals(call.getArgument(0))) {
                superuser(
                    "UPDATE ledger.balances SET version = version + 1 WHERE balance_id = ?",
                    second);
              }
              return call.callRealMethod();
            })
        .when(balanceWrites)
        .updateAmounts(anyString(), anyLong(), any(), any(), any(), any(), any());

    assertCode(
        () -> record(txn("1", src, dst).allowOverdraft().build()),
        ErrorCode.GEN_CONFLICT,
        "Optimistic locking failure");
    String first = second.equals(src) ? dst : src;
    assertThat(get(first).version()).isEqualTo(1);
    assertThat(get(first).balance()).isZero();
  }

  @Test
  void anUnknownBalanceIsNotFound() {
    String dst = balance("USD", null);
    assertCode(
        () -> record(txn("1", "bln_missing", dst).allowOverdraft().build()),
        ErrorCode.BAL_NOT_FOUND,
        "Balance with ID 'bln_missing' not found");
  }

  // IF-1, TE-3 (TestInflightTransactionFlowWithSkipQueue): a sync hold is stored INFLIGHT and
  // moves only the inflight sums.
  @Test
  void aSyncHoldIsStoredInflightAndMovesOnlyTheInflightSums() {
    String src = balance("USD", null);
    String dst = balance("USD", null);

    Transaction hold = record(txn("10", src, dst).allowOverdraft().inflight().build());

    assertThat(hold.status()).isEqualTo(TransactionStatus.INFLIGHT);
    assertThat(hold.inflight()).isTrue();
    Balance source = get(src);
    Balance destination = get(dst);
    assertThat(source.inflightDebitBalance()).isEqualTo(BigInteger.valueOf(1000));
    assertThat(source.inflightBalance()).isEqualTo(BigInteger.valueOf(-1000));
    assertThat(source.balance()).isZero();
    assertThat(destination.inflightCreditBalance()).isEqualTo(BigInteger.valueOf(1000));
    assertThat(destination.balance()).isZero();
  }

  // 09 §2.
  @Test
  void appliedAndRejectedTransactionsAreCounted() {
    String src = balance("USD", null);
    String dst = balance("USD", null);
    double applied = count("ledger.transaction.total", "status", "APPLIED");
    double rejected =
        count("ledger.transaction.rejected.total", "reason", "TXN_INSUFFICIENT_FUNDS");

    record(txn("1", src, dst).allowOverdraft().build());
    assertThatThrownBy(() -> record(txn("1", src, dst).build()));

    assertThat(count("ledger.transaction.total", "status", "APPLIED")).isEqualTo(applied + 1);
    assertThat(count("ledger.transaction.rejected.total", "reason", "TXN_INSUFFICIENT_FUNDS"))
        .isEqualTo(rejected + 1);
    assertThat(meters.find("ledger.transaction.duration").tag("path", "direct").timer())
        .isNotNull();
    assertThat(meters.find("ledger.lock.wait").tag("path", "sync").timer()).isNotNull();
  }

  private double count(String name, String... tags) {
    return meters.find(name).tags(tags).counters().stream().mapToDouble(c -> c.count()).sum();
  }

  private Transaction record(NewTransaction t) {
    return as(() -> transactions.record(t));
  }

  private Balance get(String id) {
    return as(() -> balances.get(id, false));
  }

  private String balance(String currency, @Nullable Long precision) {
    return as(() ->
            balances.create(new NewBalance(ledger, currency, null, precision, null, Map.of())))
        .balanceId();
  }

  /** Funds {@code src} from {@code @World} at precision 100. */
  private void fund(String src, String amount) {
    record(txn(amount, "@World", src).allowOverdraft().build());
  }

  private <T> T as(Supplier<T> work) {
    return TenantContext.callAs(tenant, work::get);
  }

  private static void assertCode(Runnable call, ErrorCode code, String message) {
    assertThatThrownBy(call::run)
        .isInstanceOfSatisfying(LedgerException.class, e -> assertThat(e.code()).isEqualTo(code))
        .hasMessageContaining(message);
  }

  private static void superuser(String sql, String arg) {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps = c.prepareStatement(sql)) {
      ps.setString(1, arg);
      ps.executeUpdate();
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  static Builder txn(String amount, String source, String destination) {
    return new Builder(amount, source, destination);
  }

  static final class Builder {
    private final String amount;
    private final String source;
    private final String destination;
    private String reference = "ref_" + UUID.randomUUID();
    private String currency = "USD";
    private long precision = 100;
    private boolean allowOverdraft;
    private boolean skipQueue = true;
    private boolean inflight;
    private boolean atomic;
    private @Nullable Instant effectiveDate;
    private @Nullable Instant inflightExpiryDate;
    private @Nullable Instant inflightCommitDate;
    private Map<String, Object> metaData = Map.of();

    Builder(String amount, String source, String destination) {
      this.amount = amount;
      this.source = source;
      this.destination = destination;
    }

    Builder reference(String value) {
      reference = value;
      return this;
    }

    Builder currency(String value) {
      currency = value;
      return this;
    }

    Builder precision(long value) {
      precision = value;
      return this;
    }

    Builder allowOverdraft() {
      allowOverdraft = true;
      return this;
    }

    Builder skipQueue(boolean value) {
      skipQueue = value;
      return this;
    }

    Builder inflight() {
      inflight = true;
      return this;
    }

    Builder atomic() {
      atomic = true;
      return this;
    }

    Builder expiresAt(Instant value) {
      inflightExpiryDate = value;
      return this;
    }

    Builder commitsAt(Instant value) {
      inflightCommitDate = value;
      return this;
    }

    Builder metaData(Map<String, Object> value) {
      metaData = value;
      return this;
    }

    NewTransaction build() {
      return new NewTransaction(
          new BigDecimal(amount),
          null,
          precision,
          reference,
          "test",
          currency,
          source,
          destination,
          allowOverdraft,
          BigDecimal.ZERO,
          inflight,
          atomic,
          skipQueue,
          effectiveDate,
          null,
          inflightExpiryDate,
          inflightCommitDate,
          metaData);
    }
  }
}
