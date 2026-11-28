package com.jblink.ledger.web.dto.request;

import org.jspecify.annotations.Nullable;

/**
 * One entry of {@code sources} or {@code destinations} (01 §3.4, Jblink {@code
 * model.Distribution}). Both amounts are strings, as in Jblink: {@code distribution} is {@code
 * "NN%"}, a decimal fixed amount or {@code "left"}; {@code precise_distribution} is minor units or
 * {@code "left"}. Any {@code transaction_id} sent is ignored.
 */
public record DistributionRequest(
    @Nullable String identifier,
    @Nullable String distribution,
    @Nullable String preciseDistribution) {}
