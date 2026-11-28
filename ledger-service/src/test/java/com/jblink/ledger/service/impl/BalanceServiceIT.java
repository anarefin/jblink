package com.jblink.ledger.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.ServiceTestApplication;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.LedgerException;
import com.jblink.ledger.common.exception.UnauthorizedException;
import com.jblink.ledger.common.filter.FilterCondition;
import com.jblink.ledger.common.filter.FilterOperator;
import com.jblink.ledger.common.filter.FilterQuery;
import com.jblink.ledger.common.filter.LogicalOperator;
import com.jblink.ledger.common.filter.SortOrder;
import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.BalanceService;
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.model.Balance;
import com.jblink.ledger.service.model.FilteredPage;
import com.jblink.ledger.service.model.NewBalance;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.NewTenant;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import java.math.BigInteger;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

/** 05 §3 against PostgreSQL. Ports Jblink {@code balance_test.go}. */
@SpringBootTest(
    classes = ServiceTestApplication.class,
    properties = {"spring.flyway.enabled=false", "ledger.tenancy.master-key-bcrypt-cost=4"})
@Import(LedgerContainersConfiguration.class)
class BalanceServiceIT {

  static final String GL = "general_ledger_id";

  @Autowired BalanceService balances;
  @Autowired LedgerService ledgers;
  @Autowired TenantService tenants;

  String tenant;
  String ledger;

  @BeforeEach
  void tenant() {
    tenant = newTenant();
    ledger = as(tenant, () -> ledgers.create(new NewLedger("USD", Map.of()))).ledgerId();
  }

  // TestCreateBalance, TestGetBalanceByID
  @Test
  void createThenGetWithAndWithoutTheLedger() {
    Balance created = as(tenant, () -> balances.create(balance(ledger, "USD", null, 100L)));

    assertThat(created.balanceId()).startsWith("bln_");
    assertThat(created.ledgerId()).isEqualTo(ledger);
    assertThat(created.version()).isEqualTo(1);
    assertThat(created.precision()).isEqualTo(100L);
    assertThat(created.balance()).isEqualTo(BigInteger.ZERO);
    assertThat(created.ledger()).isNull();
    assertThat(as(tenant, () -> balances.get(created.balanceId(), false))).isEqualTo(created);

    Balance withLedger = as(tenant, () -> balances.get(created.balanceId(), true));
    assertThat(withLedger.ledger()).isNotNull();
    assertThat(withLedger.ledger().ledgerId()).isEqualTo(ledger);

    assertCode(() -> as(tenant, () -> balances.get("bln_missing", false)), ErrorCode.BAL_NOT_FOUND);
    assertCode(
        () -> as(newTenant(), () -> balances.get(created.balanceId(), false)),
        ErrorCode.BAL_NOT_FOUND);
  }

  // TestGetBalanceByIndicator
  @Test
  void indicatorBalancesAreFoundByIndicatorAndCurrency() {
    Balance world = as(tenant, () -> balances.create(balance(GL, "USD", "@World", null)));
    assertThat(world.ledgerId()).isEqualTo(GL);

    assertThat(as(tenant, () -> balances.getByIndicator("@World", "USD"))).isEqualTo(world);
    assertCode(
        () -> as(tenant, () -> balances.getByIndicator("@World", "EUR")), ErrorCode.BAL_NOT_FOUND);
    assertCode(
        () -> as(tenant, () -> balances.create(balance(GL, "USD", "@World", null))),
        ErrorCode.GEN_CONFLICT);
    // D-10: another tenant has its own namespace.
    String other = newTenant();
    as(other, () -> balances.create(balance(GL, "USD", "@World", null)));
  }

  @Test
  void createRefusesUnknownLedgersAndIndicatorsOutsideTheGeneralLedger() {
    assertCode(
        () -> as(tenant, () -> balances.create(balance("ldg_missing", "USD", null, null))),
        ErrorCode.GEN_BAD_REQUEST);
    String foreign =
        as(newTenant(), () -> ledgers.create(new NewLedger("theirs", Map.of()))).ledgerId();
    assertCode(
        () -> as(tenant, () -> balances.create(balance(foreign, "USD", null, null))),
        ErrorCode.GEN_BAD_REQUEST);
    assertCode(
        () -> as(tenant, () -> balances.create(balance(ledger, "USD", "@cash", null))),
        ErrorCode.BAL_VALIDATION_ERROR);
  }

  // TestGetAllBalances
  @Test
  void listFiltersByThePublicGeneralLedgerIdAndCounts() {
    as(tenant, () -> balances.create(balance(GL, "USD", "@World", null)));
    as(tenant, () -> balances.create(balance(ledger, "USD", null, null)));
    as(tenant, () -> balances.create(balance(ledger, "EUR", null, null)));

    FilteredPage<Balance> all = as(tenant, () -> balances.list(FilterQuery.page(10, 0)));
    assertThat(all.data()).hasSize(3);
    assertThat(all.totalCount()).isNull();

    FilteredPage<Balance> general =
        as(
            tenant,
            () ->
                balances.list(
                    new FilterQuery(
                        List.of(FilterCondition.of("ledger_id", FilterOperator.EQ, GL)),
                        LogicalOperator.AND,
                        10,
                        0,
                        null,
                        SortOrder.DESC,
                        true)));
    assertThat(general.data()).extracting(Balance::indicator).containsExactly("@World");
    assertThat(general.totalCount()).isEqualTo(1);
  }

  @Test
  void nothingWorksWithoutATenant() {
    String id = as(tenant, () -> balances.create(balance(ledger, "USD", null, null))).balanceId();
    // RLS fails closed: with no tenant bound no row is visible.
    assertCode(() -> balances.get(id, false), ErrorCode.BAL_NOT_FOUND);
    assertThatThrownBy(() -> balances.list(FilterQuery.page(10, 0)))
        .isInstanceOf(UnauthorizedException.class);
    assertThatThrownBy(() -> balances.create(balance(ledger, "USD", null, null)))
        .isInstanceOf(UnauthorizedException.class);
  }

  private String newTenant() {
    return tenants.create(NewTenant.named("balances", null)).tenant().tenantId();
  }

  private static NewBalance balance(
      String ledgerId, String currency, @Nullable String indicator, @Nullable Long precision) {
    return new NewBalance(
        ledgerId, currency, null, precision, indicator, false, "FIFO", Map.of("k", "v"));
  }

  private static <T> T as(String tenant, Supplier<T> work) {
    return TenantContext.callAs(tenant, work::get);
  }

  private static void assertCode(Runnable call, ErrorCode code) {
    assertThatThrownBy(call::run)
        .isInstanceOfSatisfying(LedgerException.class, e -> assertThat(e.code()).isEqualTo(code));
  }
}
