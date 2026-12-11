package com.jblink.ledger.service.model;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;

/**
 * One tenant's end of day (jledger 17).
 *
 * @param businessDate the tenant-local day it closed
 * @param timezone the tenant's IANA zone at the time
 * @param snapshotTime when the EOD snapshots were taken
 * @param snapshots the EOD snapshots of that business date
 * @param passed whether every currency summed to zero and the hash chain verified
 * @param details {@code currencies} (currency, sum, snapshots), {@code unbalanced_currencies} and
 *     {@code chain} (the verification report)
 */
public record EodRun(
    String tenantId,
    LocalDate businessDate,
    String timezone,
    Instant snapshotTime,
    int snapshots,
    boolean passed,
    Map<String, Object> details,
    Instant createdAt) {}
