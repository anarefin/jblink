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
import com.jblink.ledger.service.LedgerService;
import com.jblink.ledger.service.ServiceTestApplication;
import com.jblink.ledger.service.model.FilteredPage;
import com.jblink.ledger.service.model.Ledger;
import com.jblink.ledger.service.model.NewLedger;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

/** 05 §2 against PostgreSQL. Ports Jblink {@code ledger_test.go}. */
@SpringBootTest(
    classes = ServiceTestApplication.class,
    properties = {"spring.flyway.enabled=false"})
@Import(LedgerContainersConfiguration.class)
class LedgerServiceIT {

  @Autowired LedgerService ledgers;

  // TestCreateLedger, TestGetLedgerByID
  @Test
  void createThenGet() {
    Ledger created = ledgers.create(new NewLedger("USD", Map.of("k", "v")));

    assertThat(created.ledgerId()).startsWith("ldg_");
    assertThat(created.metaData()).containsEntry("k", "v");
    assertThat(ledgers.get(created.ledgerId())).isEqualTo(created);
  }

  // TestGetAllLedgers
  @Test
  void listFiltersPagesAndCounts() {
    // Names are this run's own: the shared database holds every other test's ledgers.
    String name = "a_" + UUID.randomUUID();
    Ledger a = ledgers.create(new NewLedger(name, Map.of()));
    ledgers.create(new NewLedger("b", Map.of()));

    FilteredPage<Ledger> page = ledgers.list(FilterQuery.page(2, 0));
    assertThat(page.data()).hasSize(2);
    assertThat(page.totalCount()).isNull();

    FilteredPage<Ledger> one =
        ledgers.list(
            new FilterQuery(
                List.of(FilterCondition.of("name", FilterOperator.EQ, name)),
                LogicalOperator.AND,
                10,
                0,
                null,
                SortOrder.DESC,
                true));
    assertThat(one.data()).containsExactly(a);
    assertThat(one.totalCount()).isEqualTo(1);
  }

  // TestUpdateLedger
  @Test
  void renameChangesOnlyTheName() {
    Ledger created = ledgers.create(new NewLedger("old", Map.of("k", "v")));

    Ledger renamed = ledgers.rename(created.ledgerId(), "new");

    assertThat(renamed.name()).isEqualTo("new");
    assertThat(renamed.metaData()).isEqualTo(created.metaData());
    assertThat(renamed.createdAt()).isEqualTo(created.createdAt());
  }

  // TestUpdateLedgerNotFound
  @Test
  void unknownLedgersAreLgrNotFound() {
    assertThatThrownBy(() -> ledgers.rename("ldg_missing", "x"))
        .isInstanceOfSatisfying(
            LedgerException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.LGR_NOT_FOUND));
    assertThatThrownBy(() -> ledgers.get("ldg_missing"))
        .isInstanceOfSatisfying(
            LedgerException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.LGR_NOT_FOUND));
  }

  @Test
  void theGeneralLedgerIsAddressedAndShownAsGeneralLedgerId() {
    Ledger general = ledgers.get("general_ledger_id");

    assertThat(general.ledgerId()).isEqualTo("general_ledger_id");
    assertThat(general.name()).isEqualTo("General Ledger");
  }
}
