package com.jblink.ledger.web.dto.request;

import com.jblink.ledger.web.validation.ValidationEnvelope;
import jakarta.validation.constraints.NotBlank;

/** {@code PUT /ledgers/{id}} (05 §2): only the name can change; other fields are ignored. */
@ValidationEnvelope(legacyErrorsKey = true)
public record UpdateLedgerRequest(@NotBlank String name) {}
