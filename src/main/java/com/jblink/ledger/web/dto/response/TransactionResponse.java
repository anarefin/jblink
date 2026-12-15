package com.jblink.ledger.web.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.jblink.ledger.web.dto.MetaDataDocs;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * A transaction (05 §6.2, Jblink {@code model.Transaction}, in its field order). Amounts are JSON
 * numbers (API-4). Only Jblink's {@code omitempty} fields are omitted when empty (API-5): {@code
 * precise_amount}, {@code amount_string}, {@code source}, {@code destination}, {@code description},
 * the optional dates and {@code meta_data}. The split lists (ticket 10) are not part of the
 * response yet, which matches Jblink omitting them when empty. The chain columns and the request
 * fingerprint are never serialized.
 */
public record TransactionResponse(
    @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable BigInteger preciseAmount,
    BigDecimal amount,
    @JsonInclude(JsonInclude.Include.NON_EMPTY) @Nullable String amountString,
    long precision,
    BigDecimal overdraftLimit,
    String transactionId,
    String parentTransaction,
    @JsonInclude(JsonInclude.Include.NON_EMPTY) @Nullable String source,
    @JsonInclude(JsonInclude.Include.NON_EMPTY) @Nullable String destination,
    String reference,
    String currency,
    @JsonInclude(JsonInclude.Include.NON_EMPTY) @Nullable String description,
    String status,
    String hash,
    boolean allowOverdraft,
    boolean inflight,
    boolean skipQueue,
    boolean atomic,
    @JsonInclude(JsonInclude.Include.NON_EMPTY) @Nullable List<DistributionResponse> sources,
    @JsonInclude(JsonInclude.Include.NON_EMPTY) @Nullable List<DistributionResponse> destinations,
    Instant createdAt,
    @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable Instant effectiveDate,
    @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable Instant scheduledFor,
    @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable Instant inflightExpiryDate,
    @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable Instant inflightCommitDate,
    @Schema(description = MetaDataDocs.DESCRIPTION) @JsonInclude(JsonInclude.Include.NON_EMPTY)
        @Nullable Map<String, Object> metaData) {}
