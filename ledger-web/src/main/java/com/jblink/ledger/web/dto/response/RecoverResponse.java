package com.jblink.ledger.web.dto.response;

/**
 * {@code POST /transactions/recover} (05 §5): the stuck rows settled, and the threshold used in Go
 * notation ({@code 5m0s}).
 */
public record RecoverResponse(int recovered, String threshold) {}
