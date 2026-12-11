package com.jblink.ledger.web.dto.response;

import java.time.Instant;
import java.util.Map;

/** A tenant in the admin API (07 §1). Never carries the master key. */
public record TenantResponse(
    String tenantId, String name, String status, Map<String, Object> settings, Instant createdAt) {}
