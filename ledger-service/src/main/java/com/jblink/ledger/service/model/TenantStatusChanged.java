package com.jblink.ledger.service.model;

/**
 * Published inside the transaction that sets a tenant's status, so credential caches can stop (or
 * resume) serving the tenant once it commits (07 §1, §4.3).
 */
public record TenantStatusChanged(String tenantId, TenantStatus status) {}
