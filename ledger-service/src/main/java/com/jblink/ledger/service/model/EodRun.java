package com.jblink.ledger.service.model;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;

/**
 * One end of day (jledger 17).
 *
 * @param businessDate the business day it closed, in the business timezone
 * @param timezone the business timezone's ID at the time
 * @param snapshotTime when the EOD snapshots were taken
 * @param snapshots the EOD snapshots of that business date
 * @param passed whether every currency summed to zero and the hash chain verified
 * @param details {@code currencies} (currency, sum, snapshots), {@code unbalanced_currencies} and
 *     {@code chain} (the verification report)
 */
public record EodRun(
    LocalDate businessDate,
    String timezone,
    Instant snapshotTime,
    int snapshots,
    boolean passed,
    Map<String, Object> details,
    Instant createdAt) {}
