package com.jblink.ledger.web.dto.request;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.web.dto.MetaDataDocs;
import com.jblink.ledger.web.validation.ValidationEnvelope;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import java.util.Map;

/**
 * {@code POST /{entity-id}/metadata} (05 §9, Jblink {@code MetadataRequest}): {@code meta_data} is
 * required; Jblink reports a failed bind as {@code GEN_MALFORMED_REQUEST}.
 */
@ValidationEnvelope(code = ErrorCode.GEN_MALFORMED_REQUEST)
public record UpdateMetadataRequest(
    @Schema(description = MetaDataDocs.DESCRIPTION) @NotNull Map<String, Object> metaData) {}
