package com.jblink.ledger.service.model;

import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * A registered hook (05 §12, 02 §2.12; ticket 27).
 *
 * @param timeout seconds each call may take
 * @param retryCount retries after a failed call (so at most {@code retryCount + 1} calls)
 * @param lastRun when it was last called, successfully or not
 * @param lastSuccess when a call last succeeded (2xx with {@code success: true})
 */
public record Hook(
    String hookId,
    String name,
    String url,
    HookType type,
    boolean active,
    int timeout,
    int retryCount,
    Instant createdAt,
    @Nullable Instant lastRun,
    @Nullable Instant lastSuccess) {}
