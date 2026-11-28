package com.jblink.ledger.service.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.common.filter.FilterCondition;
import com.jblink.ledger.common.filter.FilterOperator;
import com.jblink.ledger.persistence.repository.TenantRepository;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 02 §2.2, ID-3: {@code general_ledger_id} at the API, {@code general_ledger_id:<tenant>} stored.
 */
class GeneralLedgerIdsTest {

  @Test
  void theStoredFormIsTheOneTenantCreationWrites() {
    assertThat(GeneralLedgerIds.STORED_PREFIX).isEqualTo(TenantRepository.GENERAL_LEDGER_PREFIX);
  }

  @Test
  void translatesInBothDirections() {
    assertThat(GeneralLedgerIds.toStored("general_ledger_id", "tnt_a"))
        .isEqualTo("general_ledger_id:tnt_a");
    assertThat(GeneralLedgerIds.toStored("ldg_1", "tnt_a")).isEqualTo("ldg_1");
    assertThat(GeneralLedgerIds.toPublic("general_ledger_id:tnt_a")).isEqualTo("general_ledger_id");
    assertThat(GeneralLedgerIds.toPublic("ldg_1")).isEqualTo("ldg_1");
  }

  @Test
  void translatesFilterOperandsOnlyForTheLedgerIdField() {
    FilterCondition in =
        new FilterCondition(
            "ledger_id", FilterOperator.IN, null, List.of("general_ledger_id", "ldg_1"));
    assertThat(GeneralLedgerIds.toStored(in, "ledger_id", "tnt_a").values())
        .containsExactly("general_ledger_id:tnt_a", "ldg_1");

    FilterCondition name = FilterCondition.of("name", FilterOperator.EQ, "general_ledger_id");
    assertThat(GeneralLedgerIds.toStored(name, "ledger_id", "tnt_a")).isEqualTo(name);
  }
}
