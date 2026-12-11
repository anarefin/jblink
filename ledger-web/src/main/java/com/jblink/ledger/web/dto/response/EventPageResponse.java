package com.jblink.ledger.web.dto.response;

import java.util.List;

/**
 * {@code GET /events} (jledger 10, D-110.1): a page of the feed.
 *
 * @param events in {@code seq} order
 * @param nextCursor the {@code after} of the next call: the last {@code seq} returned, or the
 *     {@code after} asked for when nothing is new
 */
public record EventPageResponse(List<LedgerEventResponse> events, long nextCursor) {}
