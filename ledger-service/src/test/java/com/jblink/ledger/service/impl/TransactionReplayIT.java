package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.reset;

import com.jblink.ledger.ServiceTestApplication;
import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.IdempotencyMismatchException;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.persistence.repository.TransactionRepository;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.TransactionService;
import com.jblink.ledger.service.model.Balance;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.NewTenant;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.service.model.RecordedTransaction;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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
 * Idempotent replay of {@code POST /transactions} (03 §3.1, TE-2a/b/c, D-13, CG-2) against
 * PostgreSQL: a matching resend returns the stored row without a second effect, a different request
 * with the same reference is a mismatch, and concurrent identical requests write one row.
 */
@SpringBootTest(
    classes = ServiceTestApplication.class,
    properties = {"spring.flyway.enabled=false", "ledger.tenancy.master-key-bcrypt-cost=4"})
@Import({LedgerContainersConfiguration.class, TransactionReplayIT.Meters.class})
class TransactionReplayIT {

  static final String REPLAY_METRIC = "ledger.transaction.idempotent_replay.total";

  @Autowired TransactionService transactions;
  @Autowired BalanceService balances;
  @Autowired LedgerService ledgers;
  @Autowired TenantService tenants;
  @Autowired TransactionPreparer preparer;
  @Autowired TransactionApplier applier;
  @Autowired MeterRegistry meters;

  @MockitoSpyBean TransactionRepository transactionRows;

  @TestConfiguration(proxyBeanMethods = false)
  static class Meters {
    @Bean
    MeterRegistry meterRegistry() {
      return new SimpleMeterRegistry();
    }
  }

  String tenant;
  String ledger;
  String src;
  String dst;

  @BeforeEach
  void tenant() {
    tenant = tenants.create(NewTenant.named("replay", null)).tenant().tenantId();
    ledger = as(() -> ledgers.create(new NewLedger("ops", Map.of()))).ledgerId();
    src = balance();
    dst = balance();
  }

  @AfterEach
  void unspy() {
    reset(transactionRows);
  }

  // TE-2a: same reference and fingerprint gives the stored row, flagged, and nothing moves.
  @Test
  void aMatchingResendReturnsTheStoredRowWithoutASecondEffect() {
    String reference = ref();
    RecordedTransaction first = submit(txn("1.50", reference, "first", Map.of("a", 1)));
    double replayed = count("outcome", "replayed");

    RecordedTransaction again = submit(txn("1.50", reference, "changed", Map.of("b", 2)));

    assertThat(first.replayed()).isFalse();
    assertThat(again.replayed()).isTrue();
    assertThat(again.transaction()).usingRecursiveComparison().isEqualTo(first.transaction());
    assertThat(again.transaction().status()).isEqualTo(TransactionStatus.APPLIED);
    assertThat(again.transaction().skipQueue()).isTrue();
    assertThat(get(dst).balance()).isEqualTo(BigInteger.valueOf(150));
    assertThat(get(dst).version()).isEqualTo(2);
    assertThat(rowsWith(reference)).isEqualTo(1);
    assertThat(count("outcome", "replayed")).isEqualTo(replayed + 1);
  }

  // 02 §2.7: the fingerprint lives on the row carrying the client's reference.
  @Test
  void theFingerprintIsStoredOnTheRow() {
    String reference = ref();
    submit(txn("1", reference, "x", Map.of()));
    assertThat(storedFingerprint(reference)).hasSize(32);
  }

  // TE-2b: a different request under a used reference is 409 naming the stored row.
  @Test
  void aDifferentRequestWithTheSameReferenceIsAMismatch() {
    String reference = ref();
    String id = submit(txn("1", reference, "x", Map.of())).transaction().transactionId();
    double mismatched = count("outcome", "mismatch");

    assertThatThrownBy(() -> submit(txn("2", reference, "x", Map.of())))
        .isInstanceOfSatisfying(
            IdempotencyMismatchException.class,
            e -> {
              assertThat(e.code()).isEqualTo(ErrorCode.TXN_IDEMPOTENCY_MISMATCH);
              assertThat(e.details())
                  .isEqualTo(Map.of("transaction_id", id, "reference", reference));
            });
    assertThat(get(dst).balance()).isEqualTo(BigInteger.valueOf(100));
    assertThat(count("outcome", "mismatch")).isEqualTo(mismatched + 1);
  }

  // TE-2b: a stored row without a fingerprint never matches.
  @Test
  void aStoredRowWithoutAFingerprintIsAMismatch() {
    String reference = ref();
    NewTransaction request = txn("1", reference, "x", Map.of());
    as(() ->
        applier.apply(
            tenant,
            preparer.prepare(request, TransactionStatus.APPLIED),
            TransactionApplier.Path.SYNC));
    assertThat(storedFingerprint(reference)).isNull();

    assertThatThrownBy(() -> submit(request)).isInstanceOf(IdempotencyMismatchException.class);
  }

  // 03 §3.1 rule 4: when two requests pass the lookup, the unique index decides and the loser
  // answers by the match rule without having written a balance.
  @Test
  void theLoserOfTheInsertRaceReReadsAndReplays() {
    String reference = ref();
    RecordedTransaction first = submit(txn("1", reference, "x", Map.of()));
    // Both pre-insert checks miss, as if the winner had not committed yet.
    // The repository is a JDK proxy, so "the real method" is the spy's delegating default answer.
    var real = mockingDetails(transactionRows).getMockCreationSettings().getDefaultAnswer();
    doReturn(Optional.empty()).doAnswer(real).when(transactionRows).findByReference(anyString());
    doReturn(false).when(transactionRows).existsByReference(anyString());

    RecordedTransaction loser = submit(txn("1", reference, "x", Map.of()));

    assertThat(loser.replayed()).isTrue();
    assertThat(loser.transaction().transactionId()).isEqualTo(first.transaction().transactionId());
    assertThat(get(dst).balance()).isEqualTo(BigInteger.valueOf(100));
    assertThat(get(src).version()).isEqualTo(2);
  }

  // TE-2c, 10 §4: N identical concurrent requests write one row and one balance effect.
  @Test
  void concurrentIdenticalRequestsWriteExactlyOneTransaction() throws Exception {
    String reference = ref();
    int n = 12;
    List<Future<RecordedTransaction>> results = new ArrayList<>();
    try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
      for (int i = 0; i < n; i++) {
        results.add(
            pool.submit(() ->
                TenantContext.callAs(
                    tenant, () -> transactions.submit(txn("1", reference, "x", Map.of())))));
      }
    }
    List<RecordedTransaction> answers = new ArrayList<>();
    for (Future<RecordedTransaction> r : results) {
      answers.add(r.get());
    }
    assertThat(answers.stream().filter(a -> !a.replayed())).hasSize(1);
    assertThat(answers.stream().map(a -> a.transaction().transactionId()).distinct()).hasSize(1);
    assertThat(rowsWith(reference)).isEqualTo(1);
    assertThat(get(dst).balance()).isEqualTo(BigInteger.valueOf(100));
    assertThat(get(dst).version()).isEqualTo(2);
    assertThatThrownBy(() -> submit(txn("3", reference, "x", Map.of())))
        .isInstanceOfSatisfying(
            LedgerException.class,
            e -> assertThat(e.code()).isEqualTo(ErrorCode.TXN_IDEMPOTENCY_MISMATCH));
  }

  // 11 §5: a refused request leaves its reference free, so the retry runs normally.
  @Test
  void aRequestThatFailedFundsCheckIsRetriedNormally() {
    String reference = ref();
    NewTransaction strict = txn("1", reference, "x", Map.of(), false);
    assertThatThrownBy(() -> submit(strict))
        .isInstanceOfSatisfying(
            LedgerException.class,
            e -> assertThat(e.code()).isEqualTo(ErrorCode.TXN_INSUFFICIENT_FUNDS));
    submit(txn("5", ref(), "fund", Map.of(), true, dst, src));

    RecordedTransaction retried = submit(strict);
    assertThat(retried.replayed()).isFalse();
    assertThat(retried.transaction().status()).isEqualTo(TransactionStatus.APPLIED);
  }

  private RecordedTransaction submit(NewTransaction t) {
    return as(() -> transactions.submit(t));
  }

  private NewTransaction txn(
      String amount, String reference, String description, Map<String, Object> meta) {
    return txn(amount, reference, description, meta, true);
  }

  private NewTransaction txn(
      String amount,
      String reference,
      String description,
      Map<String, Object> meta,
      boolean allowOverdraft) {
    return txn(amount, reference, description, meta, allowOverdraft, src, dst);
  }

  private static NewTransaction txn(
      String amount,
      String reference,
      String description,
      Map<String, Object> meta,
      boolean allowOverdraft,
      String source,
      String destination) {
    return new NewTransaction(
        new BigDecimal(amount),
        null,
        100,
        reference,
        description,
        "USD",
        source,
        destination,
        allowOverdraft,
        BigDecimal.ZERO,
        false,
        false,
        true,
        (Instant) null,
        null,
        null,
        null,
        meta);
  }

  private static String ref() {
    return "ref_" + UUID.randomUUID();
  }

  private double count(String... tags) {
    return meters.find(REPLAY_METRIC).tags(tags).counters().stream()
        .mapToDouble(c -> c.count())
        .sum();
  }

  private Balance get(String id) {
    return as(() -> balances.get(id, false));
  }

  private String balance() {
    return as(() ->
            balances.create(
                new NewBalance(ledger, "USD", null, null, null, false, "FIFO", Map.of())))
        .balanceId();
  }

  private <T> T as(Supplier<T> work) {
    return TenantContext.callAs(tenant, work::get);
  }

  private static long rowsWith(String reference) {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps =
            c.prepareStatement("SELECT count(*) FROM ledger.transactions WHERE reference = ?")) {
      ps.setString(1, reference);
      try (ResultSet rs = ps.executeQuery()) {
        rs.next();
        return rs.getLong(1);
      }
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  private static byte @Nullable [] storedFingerprint(String reference) {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps =
            c.prepareStatement(
                "SELECT request_fingerprint FROM ledger.transactions WHERE reference = ?")) {
      ps.setString(1, reference);
      try (ResultSet rs = ps.executeQuery()) {
        rs.next();
        return rs.getBytes(1);
      }
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }
}
