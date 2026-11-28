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
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.model.FilteredPage;
import com.jblink.ledger.service.model.Ledger;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.service.model.NewTenant;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

/** 05 §2 against PostgreSQL. Ports Jblink {@code ledger_test.go}. */
@SpringBootTest(
    classes = ServiceTestApplication.class,
    properties = {"spring.flyway.enabled=false", "ledger.tenancy.master-key-bcrypt-cost=4"})
@Import(LedgerContainersConfiguration.class)
class LedgerServiceIT {

  @Autowired LedgerService ledgers;
  @Autowired TenantService tenants;

  String tenant;

  @BeforeEach
  void tenant() {
    tenant = tenants.create(NewTenant.named("ledgers", null)).tenant().tenantId();
  }

  // TestCreateLedger, TestGetLedgerByID
  @Test
  void createThenGet() {
    Ledger created = as(() -> ledgers.create(new NewLedger("USD", Map.of("k", "v"))));

    assertThat(created.ledgerId()).startsWith("ldg_");
    assertThat(created.metaData()).containsEntry("k", "v");
    assertThat(as(() -> ledgers.get(created.ledgerId()))).isEqualTo(created);
  }

  // TestGetAllLedgers
  @Test
  void listFiltersPagesAndCounts() {
    Ledger a = as(() -> ledgers.create(new NewLedger("a", Map.of())));
    as(() -> ledgers.create(new NewLedger("b", Map.of())));

    FilteredPage<Ledger> all = as(() -> ledgers.list(FilterQuery.page(10, 0)));
    assertThat(all.data()).hasSize(3);
    assertThat(all.totalCount()).isNull();

    FilteredPage<Ledger> one =
        as(() ->
            ledgers.list(
                new FilterQuery(
                    List.of(FilterCondition.of("name", FilterOperator.EQ, "a")),
                    LogicalOperator.AND,
                    10,
                    0,
                    null,
                    SortOrder.DESC,
                    true)));
    assertThat(one.data()).containsExactly(a);
    assertThat(one.totalCount()).isEqualTo(1);
  }

  // TestUpdateLedger
  @Test
  void renameChangesOnlyTheName() {
    Ledger created = as(() -> ledgers.create(new NewLedger("old", Map.of("k", "v"))));

    Ledger renamed = as(() -> ledgers.rename(created.ledgerId(), "new"));

    assertThat(renamed.name()).isEqualTo("new");
    assertThat(renamed.metaData()).isEqualTo(created.metaData());
    assertThat(renamed.createdAt()).isEqualTo(created.createdAt());
  }

  // TestUpdateLedgerNotFound
  @Test
  void unknownLedgersAreLgrNotFound() {
    assertThatThrownBy(() -> as(() -> ledgers.rename("ldg_missing", "x")))
        .isInstanceOfSatisfying(
            LedgerException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.LGR_NOT_FOUND));
    assertThatThrownBy(() -> as(() -> ledgers.get("ldg_missing")))
        .isInstanceOfSatisfying(
            LedgerException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.LGR_NOT_FOUND));
  }

  @Test
  void theGeneralLedgerIsAddressedAndShownAsGeneralLedgerId() {
    Ledger general = as(() -> ledgers.get("general_ledger_id"));

    assertThat(general.ledgerId()).isEqualTo("general_ledger_id");
    assertThat(general.name()).isEqualTo("General Ledger");
  }

  @Test
  void withoutABoundTenantNothingIsReachable() {
    assertThatThrownBy(() -> ledgers.get("general_ledger_id"))
        .isInstanceOf(UnauthorizedException.class);
  }

  private <T> T as(Supplier<T> op) {
    return TenantContext.callAs(tenant, op::get);
  }
}
