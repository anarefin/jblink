package com.jblink.ledger.queue.hotlane;

import com.jblink.ledger.common.util.RedisKeys;
import com.jblink.ledger.queue.config.HotLaneProperties;
import java.util.Locale;
import org.redisson.api.BatchOptions;
import org.redisson.api.RBatch;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;

/**
 * The per-pair state machine of the hot-pair lane (04 §3.6), a port of Jblink {@code
 * internal/hotpairs/hotpairs.go}: {@code NORMAL → PROMOTING → HOT → COOLING_DOWN → NORMAL}. A pair
 * is (source, destination, currency) of one tenant. Its three keys follow ruling 9:
 *
 * <ul>
 *   <li>{@code ledger:{tenant}:hot:state:{pair}}, TTL 4 × {@code pair-ttl};
 *   <li>{@code ledger:{tenant}:hot:activity:{pair}}, TTL {@code pair-ttl}: recent contention;
 *   <li>{@code ledger:{tenant}:hot:contention:{pair}}, TTL {@code pair-ttl}: lock failures counted.
 * </ul>
 *
 * The TTL is the configured {@code Duration} itself (D-6: Jblink multiplied it by a unit twice).
 */
public class HotPairs {

  /** A pair's state; a missing or unknown state key is {@link #NORMAL}. */
  public enum State {
    NORMAL,
    PROMOTING,
    HOT,
    COOLING_DOWN;

    String stored() {
      return name().toLowerCase(Locale.ROOT);
    }

    static State parse(@org.jspecify.annotations.Nullable String stored) {
      if (stored == null) {
        return NORMAL;
      }
      return switch (stored) {
        case "promoting" -> PROMOTING;
        case "hot" -> HOT;
        case "cooling_down" -> COOLING_DOWN;
        default -> NORMAL;
      };
    }
  }

  /**
   * The outcome of recording one lock failure.
   *
   * @param count failures within the window, this one included
   * @param promoting the pair is (now) waiting to move to the hot lane
   */
  public record Contention(long count, boolean promoting) {}

  private final RedissonClient redisson;
  private final HotLaneProperties properties;

  public HotPairs(RedissonClient redisson, HotLaneProperties properties) {
    this.redisson = redisson;
    this.properties = properties;
  }

  /** {@code source|destination|CURRENCY} (Jblink {@code PairKey}). */
  public static String pairKey(String source, String destination, String currency) {
    return source + "|" + destination + "|" + currency.toUpperCase(Locale.ROOT);
  }

  public static String stateKey(String tenantId, String pairKey) {
    return key(tenantId, "state", pairKey);
  }

  public static String activityKey(String tenantId, String pairKey) {
    return key(tenantId, "activity", pairKey);
  }

  public static String contentionKey(String tenantId, String pairKey) {
    return key(tenantId, "contention", pairKey);
  }

  private static String key(String tenantId, String kind, String pairKey) {
    return RedisKeys.hotPair(tenantId, kind, pairKey);
  }

  public State state(String tenantId, String pairKey) {
    return State.parse(
        redisson.<String>getBucket(stateKey(tenantId, pairKey), StringCodec.INSTANCE).get());
  }

  /**
   * Counts a lock failure (and marks the pair active); at the threshold a NORMAL pair becomes
   * PROMOTING, and a pair already past NORMAL keeps its state a full state TTL longer.
   */
  public Contention recordContention(String tenantId, String pairKey) {
    RBatch batch = atomic();
    var count = batch.getAtomicLong(contentionKey(tenantId, pairKey)).incrementAndGetAsync();
    @SuppressWarnings("FutureReturnValueIgnored")
    var _ = batch.getAtomicLong(contentionKey(tenantId, pairKey)).expireAsync(properties.pairTtl());
    @SuppressWarnings("FutureReturnValueIgnored")
    var _ =
        batch
            .<String>getBucket(activityKey(tenantId, pairKey), StringCodec.INSTANCE)
            .setAsync("1", properties.pairTtl());
    batch.execute();
    long current = count.toCompletableFuture().join();
    if (current < properties.lockContentionThreshold()) {
      return new Contention(current, false);
    }
    State state = state(tenantId, pairKey);
    if (state != State.NORMAL) {
      redisson
          .getBucket(stateKey(tenantId, pairKey), StringCodec.INSTANCE)
          .expire(properties.stateTtl());
      return new Contention(current, state == State.PROMOTING);
    }
    setState(tenantId, pairKey, State.PROMOTING);
    return new Contention(current, true);
  }

  /** Whether the pair saw contention within the last {@code pair-ttl}. */
  public boolean hasRecentContention(String tenantId, String pairKey) {
    return redisson.getBucket(activityKey(tenantId, pairKey), StringCodec.INSTANCE).isExists();
  }

  /** PROMOTING → HOT, refreshing the activity window. */
  public void activateHot(String tenantId, String pairKey) {
    RBatch batch = atomic();
    @SuppressWarnings("FutureReturnValueIgnored")
    var _ =
        batch
            .<String>getBucket(stateKey(tenantId, pairKey), StringCodec.INSTANCE)
            .setAsync(State.HOT.stored(), properties.stateTtl());
    @SuppressWarnings("FutureReturnValueIgnored")
    var _ =
        batch
            .<String>getBucket(activityKey(tenantId, pairKey), StringCodec.INSTANCE)
            .setAsync("1", properties.pairTtl());
    batch.execute();
  }

  /** HOT → COOLING_DOWN. */
  public void startCoolingDown(String tenantId, String pairKey) {
    setState(tenantId, pairKey, State.COOLING_DOWN);
  }

  /** Back to NORMAL: all three keys go. */
  public void setNormal(String tenantId, String pairKey) {
    redisson
        .getKeys()
        .delete(
            stateKey(tenantId, pairKey),
            activityKey(tenantId, pairKey),
            contentionKey(tenantId, pairKey));
  }

  private void setState(String tenantId, String pairKey, State state) {
    redisson
        .<String>getBucket(stateKey(tenantId, pairKey), StringCodec.INSTANCE)
        .set(state.stored(), properties.stateTtl());
  }

  private RBatch atomic() {
    return redisson.createBatch(
        BatchOptions.defaults().executionMode(BatchOptions.ExecutionMode.IN_MEMORY_ATOMIC));
  }
}
