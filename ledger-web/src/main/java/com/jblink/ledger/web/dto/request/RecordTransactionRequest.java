package com.jblink.ledger.web.dto.request;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.web.dto.MetaDataDocs;
import com.jblink.ledger.web.validation.ValidRecordTransaction;
import com.jblink.ledger.web.validation.ValidationEnvelope;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * {@code POST /transactions} (05 §6.1, Jblink {@code api/model.RecordTransaction}). Numbers are
 * read as decimals, never {@code double} (AM-6), so a fractional {@code precision} or {@code
 * precise_amount} can be refused rather than truncated. Dates stay strings until they are checked
 * as RFC 3339. Failures use the legacy {@code errors} key (06 §1); the validator picks the code.
 * With {@code dry_run} (ticket 25) the request is previewed and nothing is written (03 §10).
 */
@ValidationEnvelope(code = ErrorCode.TXN_VALIDATION_ERROR, legacyErrorsKey = true)
@ValidRecordTransaction
public record RecordTransactionRequest(
    @Nullable BigDecimal amount,
    @Nullable BigDecimal preciseAmount,
    @Nullable BigDecimal precision,
    @Nullable String reference,
    @Nullable String description,
    @Nullable String currency,
    @Nullable String source,
    @Nullable String destination,
    @Nullable Boolean allowOverdraft,
    @Nullable BigDecimal overdraftLimit,
    @Nullable Boolean inflight,
    @Nullable Boolean skipQueue,
    @Nullable Boolean atomic,
    @Nullable String effectiveDate,
    @Nullable String scheduledFor,
    @Nullable String inflightExpiryDate,
    @Nullable String inflightCommitDate,
    @Schema(description = MetaDataDocs.DESCRIPTION) @Nullable Map<String, Object> metaData,
    @Nullable
        @Size(max = RecordTransactionRequest.MAX_DISTRIBUTIONS, message = DISTRIBUTIONS_MESSAGE)
        List<DistributionRequest> sources,
    @Nullable
        @Size(max = RecordTransactionRequest.MAX_DISTRIBUTIONS, message = DISTRIBUTIONS_MESSAGE)
        List<DistributionRequest> destinations,
    @Nullable Boolean dryRun) {

  /** The most entries one split side may carry: bounds the legs (rows, locks) of one request. */
  public static final int MAX_DISTRIBUTIONS = 100;

  static final String DISTRIBUTIONS_MESSAGE = "at most 100 distributions are allowed";
}
