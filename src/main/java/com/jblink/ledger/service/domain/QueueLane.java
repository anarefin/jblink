package com.jblink.ledger.service.domain;

import java.util.Locale;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * The lane a queued transaction was accepted on (hot-accounts spec §3, §8), saved by the server as
 * {@code meta_data.queue_lane} on the QUEUED parent and on every split leg, and carried in its
 * {@code ENQUEUE} outbox payload. A row or payload without one (written before the lane was saved)
 * is {@link #NORMAL}.
 */
public enum QueueLane {
  /** The source balance's partition stream {@code ledger:q:txn:{p}}. */
  NORMAL,
  /** The hot-pair lane {@code ledger:q:txn:hot}, while the hot lane is enabled. */
  HOT;

  /** The stored value: {@code normal} or {@code hot}. */
  public String stored() {
    return name().toLowerCase(Locale.ROOT);
  }

  /** {@link #HOT} for {@code "hot"}, otherwise (missing or unknown) {@link #NORMAL}. */
  public static QueueLane parse(@Nullable Object stored) {
    return stored != null && "hot".equals(stored.toString()) ? HOT : NORMAL;
  }

  /** The lane saved in {@code metaData}, {@link #NORMAL} when absent. */
  public static QueueLane of(@Nullable Map<String, ?> metaData) {
    return metaData == null ? NORMAL : parse(metaData.get(ServerOwnedFlags.QUEUE_LANE));
  }
}
