package com.jblink.ledger.service.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 03 §3 step 2: the hash ({@code model/model.go:69}) and the server-owned flags in {@code
 * meta_data} (D-9). Ports Jblink {@code model/model_test.go TestTransaction_HashTxn} and {@code
 * precision_edge_test.go TestHashTxn_StabilityAndSensitivity}, and the {@code
 * setTransactionMetadata} cases of {@code transaction_core_coverage_test.go}.
 */
class TransactionPreparationTest {

  private static String hash(String amount, String ref, String ccy, String src, String dst) {
    return TransactionHash.of(new BigDecimal(amount), ref, ccy, src, dst);
  }

  @Test
  void theHashIsSha256HexOfTheConcatenatedFields() {
    // printf '%s' '100.55ref_fixedUSDbln_srcbln_dst' | sha256sum
    assertThat(hash("100.55", "ref_fixed", "USD", "bln_src", "bln_dst"))
        .isEqualTo("b3a6ec667eef66e986d210a3b57e2068333405d53ee2e6e8020a11cef70b4707");
    assertThat(TransactionHash.sha256Hex("abc"))
        .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
  }

  @Test
  void theAmountIsHashedAsGoFormatsItsFloat() {
    assertThat(hash("100.50", "r", "USD", "a", "b"))
        .isEqualTo(TransactionHash.sha256Hex("100.5rUSDab"));
    assertThat(hash("100", "r", "USD", "a", "b")).isEqualTo(TransactionHash.sha256Hex("100rUSDab"));
    assertThat(hash("0", "r", "USD", "a", "b")).isEqualTo(TransactionHash.sha256Hex("0rUSDab"));
  }

  @Test
  void theHashIsDeterministicAndSensitiveToEachField() {
    String ref = hash("100.55", "ref_fixed", "USD", "bln_src", "bln_dst");
    assertThat(hash("100.55", "ref_fixed", "USD", "bln_src", "bln_dst")).isEqualTo(ref);
    assertThat(hash("100.56", "ref_fixed", "USD", "bln_src", "bln_dst")).isNotEqualTo(ref);
    assertThat(hash("100.55", "ref_other", "USD", "bln_src", "bln_dst")).isNotEqualTo(ref);
    assertThat(hash("100.55", "ref_fixed", "EUR", "bln_src", "bln_dst")).isNotEqualTo(ref);
    assertThat(hash("100.55", "ref_fixed", "USD", "bln_other", "bln_dst")).isNotEqualTo(ref);
    assertThat(hash("100.55", "ref_fixed", "USD", "bln_src", "bln_other")).isNotEqualTo(ref);
    // "amounts differing beyond 6 decimal places must not collide"
    assertThat(hash("1.00000001", "r", "USD", "a", "b"))
        .isNotEqualTo(hash("1.00000004", "r", "USD", "a", "b"));
  }

  @Test
  void flagsThatAreOnAreSetTrueAndFlagsThatAreOffAreRemoved() {
    Map<String, Object> meta = new HashMap<>();
    meta.put("inflight", "client");
    meta.put("atomic", true);
    meta.put("allow_overdraft", false);
    meta.put("overdraft_limit", 99);
    meta.put("kept", "v");
    meta.put("QUEUED_PARENT_TRANSACTION", "txn_someone_else");

    Map<String, Object> result =
        ServerOwnedFlags.apply(meta, true, false, true, new BigDecimal("50.5"));

    assertThat(result)
        .containsEntry("inflight", true)
        .containsEntry("allow_overdraft", true)
        .containsEntry("overdraft_limit", new BigDecimal("50.5"))
        .containsEntry("kept", "v")
        .doesNotContainKey("atomic")
        .doesNotContainKey("QUEUED_PARENT_TRANSACTION");
  }

  @Test
  void theOverdraftLimitIsStoredOnlyWithAllowOverdraftAndAPositiveLimit() {
    Map<String, Object> client = Map.of("overdraft_limit", 99);
    assertThat(ServerOwnedFlags.apply(client, false, false, false, new BigDecimal("50"))).isEmpty();
    assertThat(ServerOwnedFlags.apply(client, false, false, true, BigDecimal.ZERO))
        .containsOnlyKeys("allow_overdraft");
    assertThat(ServerOwnedFlags.apply(Map.of(), false, true, false, BigDecimal.ZERO))
        .containsExactly(Map.entry("atomic", true));
  }
}
