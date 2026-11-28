package com.jblink.ledger.web.dto.request;

import com.jblink.ledger.web.validation.ValidCreateAccount;
import com.jblink.ledger.web.validation.ValidationEnvelope;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * {@code POST /accounts} (05 §8, Jblink {@code api/model.CreateAccount}). Either {@code
 * balance_id}, or {@code ledger_id} + {@code identity_id} + {@code currency}. {@code name} is an
 * addition (Jblink's request has none); without it the name comes from the identity. Failures use
 * Jblink's legacy {@code errors} key (06 §1) with {@code GEN_VALIDATION_ERROR}.
 */
@ValidationEnvelope(legacyErrorsKey = true)
@ValidCreateAccount
public record CreateAccountRequest(
    @Nullable String bankName,
    @Nullable String number,
    @Nullable String currency,
    @Nullable String identityId,
    @Nullable String ledgerId,
    @Nullable String balanceId,
    @Nullable String name,
    @Nullable Map<String, Object> metaData) {}
