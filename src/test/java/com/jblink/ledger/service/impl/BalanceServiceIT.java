package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.common.filter.FilterCondition;
import com.jblink.ledger.common.filter.FilterOperator;
import com.jblink.ledger.common.filter.FilterQuery;
import com.jblink.ledger.common.filter.LogicalOperator;
import com.jblink.ledger.common.filter.SortOrder;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.ServiceTestApplication;
import com.jblink.ledger.service.model.Balance;
import com.jblink.ledger.service.model.FilteredPage;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import java.math.BigInteger;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

/** 05 §3 against PostgreSQL. Ports Jblink {@code balance_test.go}. */
@SpringBootTest(
    classes = ServiceTestApplication.class,
    properties = {"spring.flyway.enabled=false"})
@Import(LedgerContainersConfiguration.class)
class BalanceServiceIT {

  static final String GL = "general_ledger_id";

  @Autowired BalanceService balances;
  @Autowired LedgerService ledgers;

  String ledger;
  String world;

  @BeforeEach
  void setUp() {
    ledger = ledgers.create(new NewLedger("USD", Map.of())).ledgerId();
    // Indicators are unique across the ledger: each test uses its own.
    world = "@World" + UUID.randomUUID().toString().substring(0, 8);
  }

  // TestCreateBalance, TestGetBalanceByID
  @Test
  void createThenGetWithAndWithoutTheLedger() {
    Balance created = balances.create(balance(ledger, "USD", null, 100L));

    assertThat(created.balanceId()).startsWith("bln_");
    assertThat(created.ledgerId()).isEqualTo(ledger);
    assertThat(created.version()).isEqualTo(1);
    assertThat(created.precision()).isEqualTo(100L);
    assertThat(created.balance()).isEqualTo(BigInteger.ZERO);
    assertThat(created.ledger()).isNull();
    assertThat(balances.get(created.balanceId(), false)).isEqualTo(created);

    Balance withLedger = balances.get(created.balanceId(), true);
    assertThat(withLedger.ledger()).isNotNull();
    assertThat(withLedger.ledger().ledgerId()).isEqualTo(ledger);

    assertCode(() -> balances.get("bln_missing", false), ErrorCode.BAL_NOT_FOUND);
  }

  // TestGetBalanceByIndicator
  @Test
  void indicatorBalancesAreFoundByIndicatorAndCurrency() {
    Balance created = balances.create(balance(GL, "USD", world, null));
    assertThat(created.ledgerId()).isEqualTo(GL);

    assertThat(balances.getByIndicator(world, "USD")).isEqualTo(created);
    assertCode(() -> balances.getByIndicator(world, "EUR"), ErrorCode.BAL_NOT_FOUND);
    assertCode(() -> balances.create(balance(GL, "USD", world, null)), ErrorCode.GEN_CONFLICT);
    // The same indicator in another currency is a different balance.
    assertThat(balances.create(balance(GL, "EUR", world, null)).currency()).isEqualTo("EUR");
  }

  @Test
  void createRefusesUnknownLedgersAndIndicatorsOutsideTheGeneralLedger() {
    assertCode(
        () -> balances.create(balance("ldg_missing", "USD", null, null)),
        ErrorCode.GEN_BAD_REQUEST);
    assertCode(
        () -> balances.create(balance(ledger, "USD", "@cash", null)),
        ErrorCode.BAL_VALIDATION_ERROR);
  }

  // TestGetAllBalances
  @Test
  void listFiltersByThePublicGeneralLedgerIdAndCounts() {
    balances.create(balance(GL, "USD", world, null));
    balances.create(balance(ledger, "USD", null, null));
    balances.create(balance(ledger, "EUR", null, null));

    FilteredPage<Balance> mine =
        balances.list(
            new FilterQuery(
                List.of(FilterCondition.of("ledger_id", FilterOperator.EQ, ledger)),
                LogicalOperator.AND,
                10,
                0,
                null,
                SortOrder.DESC,
                false));
    assertThat(mine.data()).hasSize(2);
    assertThat(mine.totalCount()).isNull();

    FilteredPage<Balance> general =
        balances.list(
            new FilterQuery(
                List.of(
                    FilterCondition.of("ledger_id", FilterOperator.EQ, GL),
                    FilterCondition.of("indicator", FilterOperator.EQ, world)),
                LogicalOperator.AND,
                10,
                0,
                null,
                SortOrder.DESC,
                true));
    assertThat(general.data()).extracting(Balance::indicator).containsExactly(world);
    assertThat(general.totalCount()).isEqualTo(1);
  }

  private static NewBalance balance(
      String ledgerId, String currency, @Nullable String indicator, @Nullable Long precision) {
    return new NewBalance(ledgerId, currency, precision, indicator, Map.of("k", "v"));
  }

  private static void assertCode(Runnable call, ErrorCode code) {
    assertThatThrownBy(call::run)
        .isInstanceOfSatisfying(LedgerException.class, e -> assertThat(e.code()).isEqualTo(code));
  }
}
