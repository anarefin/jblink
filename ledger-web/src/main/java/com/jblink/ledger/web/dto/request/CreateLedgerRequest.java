package com.jblink.ledger.web.dto.request;

import com.jblink.ledger.web.dto.MetaDataDocs;
import com.jblink.ledger.web.validation.ValidationEnvelope;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** {@code POST /ledgers} (05 §2); failures use Jblink's legacy {@code errors} key (06 §1). */
@ValidationEnvelope(legacyErrorsKey = true)
public record CreateLedgerRequest(
    @NotBlank String name,
    @Schema(description = MetaDataDocs.DESCRIPTION) @Nullable Map<String, Object> metaData) {}
