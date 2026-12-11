package com.jblink.ledger.service.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.LedgerException;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** ID-4, 05 §9: the metadata entity from the ID prefix (Jblink {@code metadata_test.go}). */
class MetadataEntitiesTest {

  // TestGetEntityTypeFromID: the prefixes wired so far.
  @ParameterizedTest
  @CsvSource({
    "txn_123, TRANSACTION",
    "ldg_123, LEDGER",
    "bln_123, BALANCE",
    "txn_0190a6f2-1b2c-7d3e-8f40-123456789abc, TRANSACTION"
  })
  void theEntityComesFromThePrefix(String id, MetadataEntities.Type type) {
    assertThat(MetadataEntities.typeOf(id)).isEqualTo(type);
  }

  // TestGetEntityTypeFromID "Invalid ID"; bulk_ (ticket 23) is not wired; idt_ (D-105.1) is gone.
  @ParameterizedTest
  @ValueSource(strings = {"invalid_123", "bulk_123", "acc_1", "api_key_1", "idt_123"})
  void anUnknownOrUnwiredPrefixIsUnsupported(String id) {
    assertCode(id, ErrorCode.META_UNSUPPORTED_ENTITY);
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "txn_", "txn", "_123", "txn_a b", "txn_a/b", "TXN_1", "txn_é"})
  void aMalformedIdIsInvalid(String id) {
    assertCode(id, ErrorCode.META_INVALID_ENTITY_ID);
  }

  @Test
  void anOverlongIdIsInvalid() {
    assertCode("txn_" + "a".repeat(200), ErrorCode.META_INVALID_ENTITY_ID);
  }

  // TestUpdateMetadata_TransactionIgnoresOverdraftLimit: the flags leave the patch, and the
  // caller's map is untouched (TestMergeMetadataDoesNotMutateInputs).
  @Test
  void transactionPatchesLoseTheServerOwnedFlagsWithoutMutatingTheInput() {
    Map<String, Object> patch = new LinkedHashMap<>();
    patch.put("tag", "vip");
    patch.put("overdraft_limit", new BigDecimal("1000.0"));
    patch.put("inflight", false);
    patch.put("atomic", true);
    patch.put("allow_overdraft", true);
    patch.put("QUEUED_PARENT_TRANSACTION", "txn_someone_else");

    Map<String, Object> clean = MetadataEntities.patchFor(MetadataEntities.Type.TRANSACTION, patch);

    assertThat(clean).containsExactly(Map.entry("tag", "vip"));
    assertThat(patch).hasSize(6).containsEntry("overdraft_limit", new BigDecimal("1000.0"));
    assertThat(MetadataEntities.patchFor(MetadataEntities.Type.LEDGER, patch)).isEqualTo(patch);
  }

  // fix/08 bounds (Money.isBounded): a number Jackson accepts is refused before it is serialized.
  @Test
  void anOutOfRangeNumberAnywhereInThePatchIsRefused() {
    Map<String, Object> patch =
        Map.of("nested", Map.of("list", List.of(1, new BigDecimal("1E-999999999"))));
    assertThatThrownBy(() -> MetadataEntities.patchFor(MetadataEntities.Type.BALANCE, patch))
        .isInstanceOfSatisfying(
            LedgerException.class,
            e -> assertThat(e.code()).isEqualTo(ErrorCode.GEN_VALIDATION_ERROR));
    assertThat(
            MetadataEntities.patchFor(
                MetadataEntities.Type.BALANCE, Map.of("n", new BigDecimal("12.50"))))
        .containsEntry("n", new BigDecimal("12.50"));
  }

  private static void assertCode(String id, ErrorCode code) {
    assertThatThrownBy(() -> MetadataEntities.typeOf(id))
        .isInstanceOfSatisfying(LedgerException.class, e -> assertThat(e.code()).isEqualTo(code));
  }
}
