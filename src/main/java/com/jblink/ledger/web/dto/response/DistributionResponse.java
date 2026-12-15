package com.jblink.ledger.web.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import org.jspecify.annotations.Nullable;

/**
 * A split entry in a transaction response (Jblink {@code model.Distribution}, in its field order):
 * {@code precise_distribution} is omitted when empty, and {@code transaction_id} is the leg built
 * for {@code identifier} (03 §5 step 10).
 */
public record DistributionResponse(
    String identifier,
    String distribution,
    @JsonInclude(JsonInclude.Include.NON_EMPTY) @Nullable String preciseDistribution,
    String transactionId) {}
