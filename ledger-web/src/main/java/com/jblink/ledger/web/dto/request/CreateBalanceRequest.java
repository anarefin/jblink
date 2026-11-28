package com.jblink.ledger.web.dto.request;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.web.validation.ValidCreateBalance;
import com.jblink.ledger.web.validation.ValidationEnvelope;
import jakarta.validation.constraints.NotBlank;
import java.math.BigDecimal;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * {@code POST /balances} (05 §3, Jblink {@code api/model.CreateBalance}). {@code precision} is read
 * as a decimal so a fractional value can be refused rather than truncated (D-15). Failures use
 * Jblink's legacy {@code errors} key (06 §1) with {@code BAL_VALIDATION_ERROR}.
 */
@ValidationEnvelope(code = ErrorCode.BAL_VALIDATION_ERROR, legacyErrorsKey = true)
@ValidCreateBalance
public record CreateBalanceRequest(
    @NotBlank(message = "cannot be blank") @Nullable String ledgerId,
    @NotBlank(message = "cannot be blank") @Nullable String currency,
    @Nullable String identityId,
    @Nullable BigDecimal precision,
    @Nullable String indicator,
    @Nullable Boolean trackFundLineage,
    @Nullable String allocationStrategy,
    @Nullable Map<String, Object> metaData) {}
