package com.jblink.ledger.service.model;

/** The answer to an upload (05 §11): {@code {upload_id, record_count, source}}. */
public record UploadResult(String uploadId, long recordCount, String source) {}
