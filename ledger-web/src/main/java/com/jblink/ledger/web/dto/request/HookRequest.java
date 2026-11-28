package com.jblink.ledger.web.dto.request;

import org.jspecify.annotations.Nullable;

/**
 * {@code POST /hooks} and {@code PUT /hooks/{id}} (05 §12). Every field is optional here: the hook
 * rules check them and answer {@code HOOK_INVALID} in the bare shape (06 §1), and {@code type}
 * stays a string so an unknown type is a rule failure rather than an unreadable body.
 */
public record HookRequest(
    @Nullable String name,
    @Nullable String url,
    @Nullable String type,
    @Nullable Boolean active,
    @Nullable Integer timeout,
    @Nullable Integer retryCount) {}
