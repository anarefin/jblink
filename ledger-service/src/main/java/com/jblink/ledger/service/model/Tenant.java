package com.jblink.ledger.service.model;

import java.time.Instant;
import java.util.Map;

/** A tenant as the admin API shows it. It never carries the master key. */
public record Tenant(
    String tenantId,
    String name,
    TenantStatus status,
    Map<String, Object> settings,
    Instant createdAt) {}
