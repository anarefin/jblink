package com.jblink.ledger.web.dto.response;

/** {@code POST /reconciliation/upload} (05 §11): {@code {upload_id, record_count, source}}. */
public record UploadResponse(String uploadId, long recordCount, String source) {}
