package com.jblink.ledger.service.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ValidationException;
import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 08 §6 (ticket 37): lineage event types, provider names and the server-owned lineage keys. */
class LineageTest {

  private static final Map<String, Object> RESERVED =
      Map.of(
          "JBLINK_FUND_ALLOCATION", List.of(),
          "_shadow_for", "txn_x",
          "_provider", "stripe",
          "_lineage_type", "release",
          "_lineage_anything", 1,
          "_main_balance", "bln_x",
          "note", "kept");

  @Test
  void theEventTypeFollowsJblinkPrepareLineageOutbox() {
    assertThat(Lineage.typeOf("stripe", false, true)).isEqualTo(Lineage.Type.CREDIT);
    assertThat(Lineage.typeOf("stripe", true, true)).isEqualTo(Lineage.Type.BOTH);
    assertThat(Lineage.typeOf(null, true, true)).isEqualTo(Lineage.Type.DEBIT);
    assertThat(Lineage.typeOf(null, true, false)).isEqualTo(Lineage.Type.DEBIT);
    assertThat(Lineage.typeOf("stripe", false, false)).isNull();
    assertThat(Lineage.typeOf(null, false, true)).isNull();
  }

  @Test
  void providerNamesAreShortAndPlain() {
    Lineage.checkProvider(Map.of("JBLINK_LINEAGE_PROVIDER", "stripe_eu-1"));
    Lineage.checkProvider(Map.of("JBLINK_LINEAGE_PROVIDER", "p".repeat(64)));
    Lineage.checkProvider(Map.of());
    for (Object bad : List.of("", "_stripe", "a/b", "a b", "p".repeat(65), 7)) {
      assertThatThrownBy(() -> Lineage.checkProvider(Map.of("JBLINK_LINEAGE_PROVIDER", bad)))
          .isInstanceOfSatisfying(
              ValidationException.class,
              e -> assertThat(e.code()).isEqualTo(ErrorCode.TXN_VALIDATION_ERROR));
    }
  }

  @Test
  void aClientsCreateLosesTheLineageKeys() {
    assertThat(ServerOwnedFlags.apply(RESERVED, false, false, false, BigDecimal.ZERO))
        .containsOnlyKeys("note");
  }

  @Test
  void aClientsMetadataUpdateLosesTheLineageKeysOnTransactionsOnly() {
    assertThat(MetadataEntities.patchFor(MetadataEntities.Type.TRANSACTION, RESERVED))
        .containsOnlyKeys("note");
    assertThat(MetadataEntities.patchFor(MetadataEntities.Type.BALANCE, new HashMap<>(RESERVED)))
        .containsKeys("_shadow_for", "note");
  }
}
