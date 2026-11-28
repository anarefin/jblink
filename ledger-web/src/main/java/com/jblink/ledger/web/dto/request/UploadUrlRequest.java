package com.jblink.ledger.web.dto.request;

import org.jspecify.annotations.Nullable;

/** {@code POST /reconciliation/upload} as JSON (05 §11): a statement to fetch from {@code url}. */
public record UploadUrlRequest(@Nullable String url, @Nullable String source) {}
