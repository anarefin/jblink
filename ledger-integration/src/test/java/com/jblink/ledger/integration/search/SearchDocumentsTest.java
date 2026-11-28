package com.jblink.ledger.integration.search;

import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.service.model.Balance;
import com.jblink.ledger.service.model.Ledger;
import com.jblink.ledger.service.model.Transaction;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Port of Blnk's document normalization scenarios ({@code ConvertNumberField}, {@code
 * NormalizeTimeFields}, {@code ProcessMetadata}, {@code ensureSchemaFields}), plus tenancy.
 */
class SearchDocumentsTest {

  static final Instant CREATED = Instant.parse("2026-01-02T03:04:05.678Z");

  @Test
  void aLedgerCarriesItsTenantAndAnEpochCreatedAt() {
    Map<String, Object> doc =
        SearchDocuments.ledger(new Ledger("ldg_1", "ops", CREATED, Map.of("a", 1)), "tnt_a");
    assertThat(doc)
        .containsEntry("id", "ldg_1")
        .containsEntry("ledger_id", "ldg_1")
        .containsEntry("tenant_id", "tnt_a")
        .containsEntry("created_at", CREATED.getEpochSecond())
        .containsEntry("meta_data", Map.of("a", 1));
  }

  @Test
  void theGeneralLedgerDocumentIdIsTenantQualified() {
    Map<String, Object> doc =
        SearchDocuments.ledger(new Ledger("general_ledger_id", "GL", CREATED, Map.of()), "tnt_a");
    assertThat(doc)
        .containsEntry("id", "general_ledger_id:tnt_a")
        .containsEntry("ledger_id", "general_ledger_id");
  }

  @Test
  void bigIntegersAreStringsWithASortCompanionOnlyWhenTheyFit() {
    BigInteger huge = BigInteger.TEN.pow(30);
    Balance b =
        new Balance(
            "bln_1",
            "ldg_1",
            null,
            null,
            "USD",
            null,
            huge,
            huge,
            BigInteger.ZERO,
            BigInteger.valueOf(-5),
            BigInteger.ZERO,
            BigInteger.valueOf(5),
            3,
            false,
            "FIFO",
            null,
            CREATED,
            Map.of(),
            null);
    Map<String, Object> doc = SearchDocuments.balance(b, "tnt_a");
    assertThat(doc)
        .containsEntry("id", "bln_1")
        .containsEntry("balance", huge.toString())
        .doesNotContainKey("balance_sort")
        .containsEntry("inflight_balance", "-5")
        .containsEntry("inflight_balance_sort", -5L)
        .containsEntry("version", 3L)
        .containsEntry("precision", 0L)
        .containsEntry("indicator", "")
        .containsEntry("inflight_expires_at", 0L)
        .containsEntry("tenant_id", "tnt_a")
        .doesNotContainKey("identity_id");
  }

  @Test
  void aTransactionHasEveryRequiredFieldAndEpochTimes() {
    Transaction t =
        new Transaction(
            "txn_1",
            null,
            new BigDecimal("12.34"),
            "12.34",
            BigInteger.valueOf(1234),
            100,
            null,
            "bln_s",
            "bln_d",
            "ref-1",
            "USD",
            null,
            TransactionStatus.APPLIED,
            "h",
            false,
            false,
            false,
            false,
            CREATED,
            CREATED,
            null,
            null,
            null,
            Map.of("QUEUED_PARENT_TRANSACTION", "txn_0"));
    Map<String, Object> doc = SearchDocuments.transaction(t, "tnt_a");
    assertThat(doc)
        .containsEntry("id", "txn_1")
        .containsEntry("precise_amount", "1234")
        .containsEntry("precise_amount_sort", 1234L)
        .containsEntry("amount", new BigDecimal("12.34"))
        .containsEntry("precision", 100L)
        .containsEntry("parent_transaction", "")
        .containsEntry("description", "")
        .containsEntry("status", "APPLIED")
        .containsEntry("scheduled_for", 0L)
        .containsEntry("inflight_expiry_date", 0L)
        .containsEntry("effective_date", CREATED.getEpochSecond())
        .containsEntry("created_at", CREATED.getEpochSecond())
        .containsEntry("source", "bln_s")
        .containsEntry("tenant_id", "tnt_a");
    assertThat(doc.get("meta_data")).isEqualTo(Map.of("QUEUED_PARENT_TRANSACTION", "txn_0"));
  }
}
