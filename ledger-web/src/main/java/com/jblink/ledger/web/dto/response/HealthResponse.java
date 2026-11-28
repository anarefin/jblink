package com.jblink.ledger.web.dto.response;

/** Body of {@code GET /health}: {@code {"status":"UP"}} or {@code {"status":"DOWN"}}. */
public record HealthResponse(String status) {}
