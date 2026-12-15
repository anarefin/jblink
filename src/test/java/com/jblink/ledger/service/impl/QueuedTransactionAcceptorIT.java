package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;

import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ServiceUnavailableException;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.QueueBackpressure;
import com.jblink.ledger.service.ServiceTestApplication;
import com.jblink.ledger.service.TransactionService;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.NewTransaction;
import com.jblink.ledger.service.model.RecordedTransaction;
import com.jblink.ledger.testsupport.LedgerContainers;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * 04 §9 against PostgreSQL: with all 20 queued save slots ({@code
 * ledger.queue.max-concurrent-saves}, the default) held, the 21st queued request is refused with
 * 503 {@code QUEUE_BACKPRESSURE} after {@code save-wait-timeout} and its row is never saved. The
 * holders are parked inside the slot, in indicator resolution, before they open a transaction.
 */
@SpringBootTest(
    classes = ServiceTestApplication.class,
    properties = {"spring.flyway.enabled=false", "ledger.queue.save-wait-timeout=300ms"})
@Import({LedgerContainersConfiguration.class, QueuedTransactionAcceptorIT.Meters.class})
class QueuedTransactionAcceptorIT {

  static final int SLOTS = 20;

  @TestConfiguration(proxyBeanMethods = false)
  static class Meters {
    @Bean
    MeterRegistry meterRegistry() {
      return new SimpleMeterRegistry();
    }
  }

  @Autowired TransactionService transactions;
  @Autowired BalanceService balances;
  @Autowired LedgerService ledgers;
  @Autowired MeterRegistry meters;

  @MockitoSpyBean IndicatorResolver indicators;

  @AfterEach
  void unspy() {
    reset(indicators);
  }

  @Test
  void theRequestBeyondTheSaveSlotsGets503AndIsNotSaved() throws Exception {
    String ledger = ledgers.create(new NewLedger("ops", Map.of())).ledgerId();
    String held = balance(ledger);
    String free = balance(ledger);
    String dst = balance(ledger);

    CountDownLatch inside = new CountDownLatch(SLOTS);
    CountDownLatch release = new CountDownLatch(1);
    doAnswer(
            invocation -> {
              inside.countDown();
              release.await(30, TimeUnit.SECONDS);
              return invocation.callRealMethod();
            })
        .when(indicators)
        .resolve(argThat(held::equals), anyString(), anyLong());

    List<Future<RecordedTransaction>> holders = new ArrayList<>();
    try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
      try {
        for (int i = 0; i < SLOTS; i++) {
          holders.add(pool.submit(() -> transactions.submit(queued(held, dst, ref()))));
        }
        assertThat(inside.await(30, TimeUnit.SECONDS)).isTrue();

        String refused = ref();
        assertThatThrownBy(() -> transactions.submit(queued(free, dst, refused)))
            .isInstanceOfSatisfying(
                ServiceUnavailableException.class,
                e -> assertThat(e.code()).isEqualTo(ErrorCode.QUEUE_BACKPRESSURE));
        assertThat(rows(refused)).isZero();
        assertThat(rejected()).isEqualTo(1.0);
      } finally {
        release.countDown();
      }
      for (Future<RecordedTransaction> holder : holders) {
        assertThat(holder.get(30, TimeUnit.SECONDS).transaction().status())
            .isEqualTo(TransactionStatus.QUEUED);
      }
    }

    // The slots are free again.
    String later = ref();
    assertThat(transactions.submit(queued(free, dst, later)).transaction().status())
        .isEqualTo(TransactionStatus.QUEUED);
    assertThat(rows(later)).isEqualTo(1);
  }

  private double rejected() {
    Counter counter =
        meters
            .find(QueueBackpressure.REJECTED_METRIC)
            .tag("queue", QueueBackpressure.QUEUE_TAG)
            .tag("reason", "save_slots")
            .counter();
    return counter == null ? 0 : counter.count();
  }

  private static NewTransaction queued(String src, String dst, String reference) {
    return TransactionServiceIT.txn("1", src, dst)
        .skipQueue(false)
        .allowOverdraft()
        .reference(reference)
        .build();
  }

  private static String ref() {
    return "ref_" + UUID.randomUUID();
  }

  private String balance(String ledger) {
    return balances.create(new NewBalance(ledger, "USD", 100L, null, Map.of())).balanceId();
  }

  private static int rows(String reference) {
    try (Connection c = LedgerContainers.superuserConnection();
        PreparedStatement ps =
            c.prepareStatement("SELECT count(*) FROM ledger.transactions WHERE reference = ?")) {
      ps.setString(1, reference);
      try (ResultSet rs = ps.executeQuery()) {
        rs.next();
        return rs.getInt(1);
      }
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }
}
