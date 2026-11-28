package com.jblink.ledger.web.dto.response;

import java.time.Instant;
import java.util.Map;

/** A ledger (05 §2, Blnk {@code model.Ledger}). */
public record LedgerResponse(
    String ledgerId, String name, Instant createdAt, Map<String, Object> metaData) {}
