package com.jblink.ledger.service.model;

import java.time.Instant;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * A tenant as the admin API shows it. It never carries the master key or the webhook secret.
 *
 * @param webhookSecretSet whether a webhook secret is stored
 */
public record Tenant(
    String tenantId,
    String name,
    TenantStatus status,
    @Nullable String webhookUrl,
    boolean webhookSecretSet,
    Map<String, String> webhookHeaders,
    Map<String, Object> settings,
    Instant createdAt) {}
