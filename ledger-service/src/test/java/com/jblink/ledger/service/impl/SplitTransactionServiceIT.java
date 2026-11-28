package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.ServiceTestApplication;
import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.persistence.entity.TransactionEntity;
import com.jblink.ledger.persistence.repository.TransactionRepository;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.SplitTransactionService;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.TransactionService;
import com.jblink.ledger.service.model.Distribution;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.NewSplitTransaction;
import com.jblink.ledger.service.model.NewTenant;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.service.model.SplitTransaction;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import java.math.BigInteger;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.support.TransactionTemplate;

/** Sync splits against PostgreSQL (03 §3 step 7, §3.1, §4 step 11, §5). */
@SpringBootTest(
    classes = ServiceTestApplication.class,
    properties = {"spring.flyway.enabled=false", "ledger.tenancy.master-key-bcrypt-cost=4"})
@Import(LedgerContainersConfiguration.class)
class SplitTransactionServiceIT {

  @Autowired SplitTransactionService splits;
  @Autowired TransactionService transactions;
  @Autowired BalanceService balances;
  @Autowired LedgerService ledgers;
  @Autowired TenantService tenants;
  @Autowired TransactionRepository rows;
  @Autowired TransactionTemplate tx;

  String tenant;
  String ledger;

  @BeforeEach
  void tenant() {
    tenant = tenants.create(NewTenant.named("splits", null)).tenant().tenantId();
    ledger = as(() -> ledgers.create(new NewLedger("ops", Map.of()))).ledgerId();
  }

  // 03 §5 step 10, 01 §3.4: legs <ref>_n, parent = the original, ids written back in order.
  @Test
  void eachLegIsStoredWithItsReferenceParentAndAmount() {
    String src = balance();
    String a = balance();
    String b = balance();
    NewTransaction base =
        TransactionServiceIT.txn("10", src, "").reference("ref_split").allowOverdraft().build();

    SplitTransaction split =
        as(() ->
            splits.record(
                new NewSplitTransaction(
                    base, List.of(), List.of(dist(a, "70%"), dist(b, "left"), dist(a, "10%")))));

    assertThat(split.transaction().status()).isEqualTo(TransactionStatus.APPLIED);
    assertThat(split.transaction().reference()).isEqualTo("ref_split");
    assertThat(split.transaction().destination()).isEmpty();
    assertThat(split.sources()).isEmpty();
    List<Distribution> written = split.destinations();
    assertThat(written).extracting(Distribution::identifier).containsExactly(a, b, a);
    assertThat(written.get(0).transactionId()).isEqualTo(written.get(2).transactionId());

    TransactionEntity first = row("ref_split_1");
    assertThat(first.getTransactionId()).isEqualTo(written.get(0).transactionId());
    assertThat(first.getParentTransaction()).isEqualTo(split.transaction().transactionId());
    assertThat(first.getSource()).isEqualTo(src);
    assertThat(first.getDestination()).isEqualTo(a);
    assertThat(first.getStatus()).isEqualTo(TransactionStatus.APPLIED);
    // A repeated identifier (Blnk): its last share is kept, then the 70% gap of totalPct goes to
    // the largest percentage share, so a ends with 80% and left with 20%.
    assertThat(first.getPreciseAmount()).isEqualTo(BigInteger.valueOf(800));
    assertThat(row("ref_split_2").getPreciseAmount()).isEqualTo(BigInteger.valueOf(200));
    Boolean bareStored = as(() -> tx.execute(s -> rows.existsByReference("ref_split")));
    assertThat(bareStored).isFalse();
    assertThat(as(() -> balances.get(src, false)).debitBalance())
        .isEqualTo(BigInteger.valueOf(1000));
  }

  // 03 §3.1: no replay for sync splits.
  @Test
  void aRetryIsADuplicateReferenceOnTheFirstLeg() {
    String src = balance();
    NewSplitTransaction request =
        new NewSplitTransaction(
            TransactionServiceIT.txn("1", src, "").reference("ref_retry").allowOverdraft().build(),
            List.of(),
            List.of(dist(balance(), "left")));
    as(() -> splits.record(request));
    assertThatThrownBy(() -> as(() -> splits.record(request)))
        .isInstanceOfSatisfying(
            LedgerException.class,
            e -> assertThat(e.code()).isEqualTo(ErrorCode.TXN_DUPLICATE_REFERENCE))
        .hasMessage("reference ref_retry_1 has already been used");
  }

  // An @indicator leg and the single side resolving to the same balance is refused.
  @Test
  void aLegResolvingToItsOwnSourceIsRefused() {
    String world = as(() -> transactionsFund());
    NewSplitTransaction request =
        new NewSplitTransaction(
            TransactionServiceIT.txn("1", world, "").allowOverdraft().build(),
            List.of(),
            List.of(dist("@World", "left")));
    assertThatThrownBy(() -> as(() -> splits.record(request)))
        .isInstanceOfSatisfying(
            LedgerException.class,
            e -> assertThat(e.code()).isEqualTo(ErrorCode.TXN_VALIDATION_ERROR));
  }

  @Test
  void scheduledAndInflightSplitsAreNotAvailableYet() {
    NewTransaction queued = TransactionServiceIT.txn("1", "bln_a", "").skipQueue(false).build();
    NewTransaction scheduled =
        new NewTransaction(
            queued.amount(),
            queued.preciseAmount(),
            queued.precision(),
            queued.reference(),
            queued.description(),
            queued.currency(),
            queued.source(),
            queued.destination(),
            queued.allowOverdraft(),
            queued.overdraftLimit(),
            queued.inflight(),
            queued.atomic(),
            queued.skipQueue(),
            null,
            java.time.Instant.now().plusSeconds(3600),
            null,
            null,
            queued.metaData());
    for (NewTransaction base :
        List.of(scheduled, TransactionServiceIT.txn("1", "bln_a", "").inflight().build())) {
      assertThatThrownBy(() ->
              as(() ->
                  splits.record(
                      new NewSplitTransaction(base, List.of(), List.of(dist("bln_b", "left"))))))
          .isInstanceOfSatisfying(
              LedgerException.class,
              e -> assertThat(e.code()).isEqualTo(ErrorCode.TXN_VALIDATION_ERROR));
    }
  }

  /** The @World balance's id, created by funding a balance from it. */
  private String transactionsFund() {
    transactions.record(
        TransactionServiceIT.txn("1", "@World", balance()).allowOverdraft().build());
    return balances.getByIndicator("@World", "USD").balanceId();
  }

  private TransactionEntity row(String reference) {
    return as(() -> tx.execute(s -> rows.findByReference(reference).orElseThrow()));
  }

  private static Distribution dist(String identifier, String distribution) {
    return new Distribution(identifier, distribution, "", "");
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
}
