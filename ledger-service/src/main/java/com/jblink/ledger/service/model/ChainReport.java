package com.jblink.ledger.service.model;

import org.jspecify.annotations.Nullable;

/**
 * The outcome of replaying one tenant's hash chain from genesis (03 §13; Jblink {@code
 * ChainVerifyResult}).
 *
 * @param lastSeq the last {@code chain_seq} verified
 * @param headHash the head after the last verified link (genesis for an empty chain)
 * @param brokenSeq the {@code chain_seq} of the first divergence; {@code null} when verified
 * @param brokenTransactionId the row at {@code brokenSeq}; {@code null} when verified or when the
 *     divergence is in {@code chain_state}
 * @param reason why the chain is broken; {@code null} when verified
 */
public record ChainReport(
    String tenantId,
    boolean verified,
    long lastSeq,
    String headHash,
    @Nullable Long brokenSeq,
    @Nullable String brokenTransactionId,
    @Nullable String reason) {}
