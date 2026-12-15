package com.jblink.ledger.web.mapper;

import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.common.enums.TransactionStatus;
import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.service.domain.BalanceAmounts;
import com.jblink.ledger.service.model.BulkPreview;
import com.jblink.ledger.service.model.TransactionPreview;
import com.jblink.ledger.service.model.TransactionPreview.BalanceProjection;
import com.jblink.ledger.service.model.TransactionPreview.LegProjection;
import com.jblink.ledger.web.dto.response.BulkPreviewResponse;
import com.jblink.ledger.web.dto.response.TransactionPreviewResponse;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Preview construction and rendering (03 §10, API-4). */
class PreviewMapperTest {

  static final BalanceAmounts BEFORE =
      new BalanceAmounts(
          BigInteger.valueOf(10_000), BigInteger.ZERO, BigInteger.ZERO, BigInteger.valueOf(500));
  static final BalanceAmounts AFTER =
      new BalanceAmounts(
          BigInteger.valueOf(10_000),
          BigInteger.valueOf(3000),
          BigInteger.ZERO,
          BigInteger.valueOf(500));

  @Test
  void anAppliedPreviewRendersEveryField() {
    TransactionPreview p =
        new TransactionPreview(
            true,
            null,
            null,
            TransactionStatus.APPLIED,
            "ref_1",
            "USD",
            new BigDecimal("30"),
            BigInteger.valueOf(3000),
            100,
            List.of(
                new BalanceProjection(
                    "bln_a", "source", "USD", false, BEFORE, AFTER, BigInteger.valueOf(1000))),
            List.of(
                new LegProjection(
                    "bln_b", "destination", "ref_1_1", BigInteger.valueOf(3000), BigDecimal.TEN)),
            List.of("n"));

    TransactionPreviewResponse r = PreviewMapper.toResponse(p);

    assertThat(r.dryRun()).isTrue();
    assertThat(r.status()).isEqualTo("APPLIED");
    assertThat(r.rejection()).isNull();
    var b = r.balances().getFirst();
    assertThat(b.currentBalance()).isEqualTo(BigInteger.valueOf(10_000));
    assertThat(b.currentAvailable()).isEqualTo(BigInteger.valueOf(8500));
    assertThat(b.resultingBalance()).isEqualTo(BigInteger.valueOf(7000));
    assertThat(b.resultingAvailable()).isEqualTo(BigInteger.valueOf(5500));
    assertThat(b.resultingDebitBalance()).isEqualTo(BigInteger.valueOf(3000));
    assertThat(b.currentInflightDebitBalance()).isEqualTo(BigInteger.valueOf(500));
    assertThat(r.legs().getFirst().reference()).isEqualTo("ref_1_1");
    assertThat(r.notes()).containsExactly("n");
  }

  // Jblink Finalize: a projection that would not apply has no status.
  @Test
  void aRejectedPreviewHasNoStatusAndCarriesTheCode() {
    TransactionPreview p =
        new TransactionPreview(
            false,
            new TransactionPreview.Rejection(
                ErrorCode.TXN_INSUFFICIENT_FUNDS, "insufficient_funds", "no"),
            "commit",
            TransactionStatus.APPLIED,
            null,
            null,
            BigDecimal.ZERO,
            BigInteger.ZERO,
            1,
            List.of(),
            List.of(),
            List.of());

    TransactionPreviewResponse r = PreviewMapper.toResponse(p);
    assertThat(r.status()).isNull();
    assertThat(r.operation()).isEqualTo("commit");
    assertThat(r.rejection().code()).isEqualTo("TXN_INSUFFICIENT_FUNDS");

    BulkPreviewResponse bulk =
        PreviewMapper.toResponse(
            new BulkPreview(false, true, true, List.of(p), List.of(), List.of()));
    assertThat(bulk.dryRun()).isTrue();
    assertThat(bulk.cumulative()).isTrue();
    assertThat(bulk.atomic()).isTrue();
    assertThat(bulk.results()).hasSize(1);
  }
}
