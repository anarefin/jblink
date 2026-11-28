package com.jblink.ledger.service.model;

import org.jspecify.annotations.Nullable;

/**
 * A hook definition as a client sent it ({@code POST /hooks}, {@code PUT /hooks/{id}}; 05 §12),
 * before validation and defaults ({@code com.jblink.ledger.service.domain.HookRules}).
 *
 * @param timeout seconds; absent or non-positive means 30
 * @param retryCount 0–10; absent means 3
 */
public record NewHook(
    @Nullable String name,
    @Nullable String url,
    @Nullable String type,
    @Nullable Boolean active,
    @Nullable Integer timeout,
    @Nullable Integer retryCount) {}
