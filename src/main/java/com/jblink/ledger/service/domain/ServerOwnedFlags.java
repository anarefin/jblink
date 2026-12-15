package com.jblink.ledger.service.domain;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * D-9 (03 §3 step 2, Jblink {@code setTransactionMetadata}): the execution flags are columns and
 * are mirrored into {@code meta_data}. A flag that is on is {@code true}, a flag that is off is
 * removed, and {@code overdraft_limit} is kept only when {@code allow_overdraft} and the limit is
 * positive. These keys are server-owned: client values are always overwritten.
 */
public final class ServerOwnedFlags {

  public static final String INFLIGHT = "inflight";
  public static final String ATOMIC = "atomic";
  public static final String ALLOW_OVERDRAFT = "allow_overdraft";
  public static final String OVERDRAFT_LIMIT = "overdraft_limit";

  /**
   * The queued-parent link (Jblink parity). Server-owned like the flags: only the queued path sets
   * it ({@code QueueCopies}), so a client value is dropped at create and on metadata updates.
   */
  public static final String QUEUED_PARENT_TRANSACTION = "QUEUED_PARENT_TRANSACTION";

  /**
   * The lane a queued transaction was accepted on, {@code normal} or {@code hot} (hot-accounts spec
   * §3, §8; {@link QueueLane}). Server-owned: only the queued writer sets it, so a client value is
   * dropped at create and on metadata updates.
   */
  public static final String QUEUE_LANE = "queue_lane";

  private ServerOwnedFlags() {}

  /** A copy of {@code metaData} with the flags written over it. */
  public static Map<String, Object> apply(
      Map<String, Object> metaData,
      boolean inflight,
      boolean atomic,
      boolean allowOverdraft,
      BigDecimal overdraftLimit) {
    Map<String, Object> result = new LinkedHashMap<>(metaData);
    result.remove(QUEUED_PARENT_TRANSACTION);
    result.remove(QUEUE_LANE);
    flag(result, INFLIGHT, inflight);
    flag(result, ATOMIC, atomic);
    flag(result, ALLOW_OVERDRAFT, allowOverdraft);
    result.remove(OVERDRAFT_LIMIT);
    if (allowOverdraft && overdraftLimit.signum() > 0) {
      result.put(OVERDRAFT_LIMIT, overdraftLimit);
    }
    return result;
  }

  private static void flag(Map<String, Object> meta, String key, boolean on) {
    if (on) {
      meta.put(key, true);
    } else {
      meta.remove(key);
    }
  }
}
