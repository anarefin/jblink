package com.jblink.ledger.web.dto.request;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.web.dto.MetaDataDocs;
import com.jblink.ledger.web.validation.ValidCreateBalance;
import com.jblink.ledger.web.validation.ValidationEnvelope;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import java.math.BigDecimal;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * {@code POST /balances} (05 §3, Jblink {@code api/model.CreateBalance}). {@code precision} is read
 * as a decimal so a fractional value can be refused rather than truncated (D-15). Failures use
 * Jblink's legacy {@code errors} key (06 §1) with {@code BAL_VALIDATION_ERROR}; a bad {@code
 * hot.shard_count} is reported under {@code errors.hot}.
 *
 * <p>{@code track_fund_lineage} and {@code allocation_strategy} belonged to fund lineage, which is
 * removed (jledger Q14/15, D-102.2). They are read only so that a request sending either one is
 * refused with 400 as an unknown parameter (D-16) instead of being silently dropped, and are left
 * out of the OpenAPI document. {@code identity_id} is handled the same way: identities are removed
 * (jledger Q8, Q14/15, D-105.1).
 */
@ValidationEnvelope(code = ErrorCode.BAL_VALIDATION_ERROR, legacyErrorsKey = true)
@ValidCreateBalance
public record CreateBalanceRequest(
    @NotBlank(message = "cannot be blank") @Nullable String ledgerId,
    @NotBlank(message = "cannot be blank") @Nullable String currency,
    @Schema(hidden = true) @Nullable Object identityId,
    @Nullable BigDecimal precision,
    @Nullable String indicator,
    @Schema(hidden = true) @Nullable Object trackFundLineage,
    @Schema(hidden = true) @Nullable Object allocationStrategy,
    @Schema(description = MetaDataDocs.DESCRIPTION) @Nullable Map<String, Object> metaData,
    @Nullable Hot hot) {

  /**
   * {@code hot: {shard_count}} (jledger 14, D-114): make the balance hot with that many shards, one
   * of 8, 16, 32, 64; {@code hot: {}} means 32. Read as a decimal so a fractional count is refused
   * rather than truncated.
   */
  public record Hot(@Nullable BigDecimal shardCount) {}
}
