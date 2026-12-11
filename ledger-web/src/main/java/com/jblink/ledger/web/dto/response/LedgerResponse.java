package com.jblink.ledger.web.dto.response;

import com.jblink.ledger.web.dto.MetaDataDocs;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.Map;

/** A ledger (05 §2, Jblink {@code model.Ledger}). */
public record LedgerResponse(
    String ledgerId,
    String name,
    Instant createdAt,
    @Schema(description = MetaDataDocs.DESCRIPTION) Map<String, Object> metaData) {}
