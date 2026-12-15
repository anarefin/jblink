package com.jblink.ledger.service.model;

/**
 * The CDC replication slot's state (jledger 18).
 *
 * @param active whether a consumer (Debezium) is connected to it
 * @param lagBytes WAL bytes written since the position the consumer last confirmed
 */
public record CdcSlot(boolean active, long lagBytes) {}
