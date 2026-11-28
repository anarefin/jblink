package com.jblink.ledger.web.dto.response;

import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * A hook (05 §12; Jblink {@code hooks.Hook}). {@code last_success} is when a call last succeeded
 * (02 §2.12 stores a time, where Jblink kept a flag); both run fields are {@code null} until the
 * first call.
 */
public record HookResponse(
    String id,
    String name,
    String url,
    String type,
    boolean active,
    int timeout,
    int retryCount,
    Instant createdAt,
    @Nullable Instant lastRun,
    @Nullable Instant lastSuccess) {}
