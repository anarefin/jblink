package com.jblink.ledger.web.dto.response;

import com.jblink.ledger.service.model.ChainReport;
import org.jspecify.annotations.Nullable;

/**
 * {@code GET /admin/verify-chain} (03 §13): the same report as the {@code verify-chain} command.
 * The {@code broken_*} fields and {@code reason} are null when the chain is intact.
 *
 * @param verified whether the ledger's chain is intact
 * @param lastSeq the last {@code chain_seq} verified
 * @param headHash the head after the last verified link
 */
public record ChainVerificationResponse(
    boolean verified,
    long lastSeq,
    String headHash,
    @Nullable Long brokenSeq,
    @Nullable String brokenTransactionId,
    @Nullable String reason) {

  public static ChainVerificationResponse of(ChainReport r) {
    return new ChainVerificationResponse(
        r.verified(),
        r.lastSeq(),
        r.headHash(),
        r.brokenSeq(),
        r.brokenTransactionId(),
        r.reason());
  }
}
