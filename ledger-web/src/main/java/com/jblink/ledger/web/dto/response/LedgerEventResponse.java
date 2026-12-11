package com.jblink.ledger.web.dto.response;

import java.time.Instant;
import java.util.Map;

/**
 * One event of {@code GET /events} (jledger 10, D-110.1).
 *
 * @param seq the tenant-wide position, gap-free from 1; pass the last one handled as {@code after}
 * @param eventId unique per event: deduplicate on it
 * @param type the event name, kept from the upstream product Blnk, such as {@code
 *     transaction.applied}
 * @param aggregateType what the event is about, such as {@code transaction}
 * @param aggregateId the id of that entity
 * @param payload the snapshot at commit; {@code payload.data} of a transaction event is the
 *     transaction as committed
 */
public record LedgerEventResponse(
    long seq,
    String eventId,
    String type,
    String aggregateType,
    String aggregateId,
    Map<String, Object> payload,
    Instant occurredAt) {}
