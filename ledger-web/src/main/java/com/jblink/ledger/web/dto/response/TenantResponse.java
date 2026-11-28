package com.jblink.ledger.web.dto.response;

import java.time.Instant;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** A tenant in the admin API (07 §1). Never carries the master key or the webhook secret. */
public record TenantResponse(
    String tenantId,
    String name,
    String status,
    @Nullable String webhookUrl,
    boolean webhookSecretSet,
    Map<String, String> webhookHeaders,
    Map<String, Object> settings,
    Instant createdAt) {}
