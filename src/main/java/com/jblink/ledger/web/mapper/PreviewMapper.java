package com.jblink.ledger.web.mapper;

import com.jblink.ledger.service.model.BulkPreview;
import com.jblink.ledger.service.model.TransactionPreview;
import com.jblink.ledger.service.model.TransactionPreview.BalanceProjection;
import com.jblink.ledger.web.dto.response.BulkPreviewResponse;
import com.jblink.ledger.web.dto.response.TransactionPreviewResponse;

/** Renders dry-run previews (03 §10). */
public final class PreviewMapper {

  private PreviewMapper() {}

  public static TransactionPreviewResponse toResponse(TransactionPreview p) {
    TransactionPreview.Rejection r = p.rejection();
    return new TransactionPreviewResponse(
        true,
        p.wouldApply(),
        r == null
            ? null
            : new TransactionPreviewResponse.Rejection(r.code().name(), r.reason(), r.message()),
        p.operation(),
        p.status() == null ? null : p.status().name(),
        p.reference(),
        p.currency(),
        p.amount(),
        p.preciseAmount(),
        p.precision(),
        p.balances().stream().map(PreviewMapper::balance).toList(),
        p.legs().stream()
            .map(l ->
                new TransactionPreviewResponse.Leg(
                    l.identifier(), l.role(), l.reference(), l.preciseAmount(), l.amount()))
            .toList(),
        p.notes());
  }

  public static BulkPreviewResponse toResponse(BulkPreview p) {
    return new BulkPreviewResponse(
        true,
        p.wouldApply(),
        p.cumulative(),
        p.atomic(),
        p.results().stream().map(PreviewMapper::toResponse).toList(),
        p.balances().stream().map(PreviewMapper::balance).toList(),
        p.notes());
  }

  private static TransactionPreviewResponse.Balance balance(BalanceProjection b) {
    return new TransactionPreviewResponse.Balance(
        b.balanceId(),
        b.role(),
        b.currency(),
        b.virtual(),
        b.current().balance(),
        b.currentAvailable(),
        b.current().creditBalance(),
        b.current().debitBalance(),
        b.current().inflightDebitBalance(),
        b.current().inflightCreditBalance(),
        b.resulting().balance(),
        b.resultingAvailable(),
        b.resulting().creditBalance(),
        b.resulting().debitBalance(),
        b.resulting().inflightDebitBalance(),
        b.resulting().inflightCreditBalance());
  }
}
