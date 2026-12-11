package com.jblink.ledger.service.model;

import java.time.Instant;
import java.util.Map;

/**
 * One event of the {@code ledger_events} log (jledger 10, D-110.1).
 *
 * @param seq the per-tenant position, gap-free from 1
 * @param eventId a unique id; consumers deduplicate on it
 * @param type the event name, kept from the upstream product Blnk, such as {@code
 *     transaction.applied}
 * @param payload the snapshot at commit; {@code event} names the type and, for a transaction event,
 *     {@code data} is the transaction as committed
 */
public record LedgerEvent(
    long seq,
    String eventId,
    String type,
    String aggregateType,
    String aggregateId,
    Map<String, Object> payload,
    Instant occurredAt) {}
