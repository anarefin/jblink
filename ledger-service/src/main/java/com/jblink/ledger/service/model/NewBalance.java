package com.jblink.ledger.service.model;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * {@code POST /balances} (05 §3, 01 §3.2), already validated and normalized at the boundary.
 *
 * @param ledgerId as the client sent it ({@code general_ledger_id} for the general ledger)
 * @param precision the fixed precision (D-15), or {@code null} to leave it to the first transaction
 * @param allocationStrategy {@code FIFO}, {@code LIFO} or {@code PROPORTIONAL}
 * @param shardCount a hot balance's shard count, one of {@link #SHARD_COUNTS} (jledger 14, D-114),
 *     or {@code null} for an ordinary balance
 */
public record NewBalance(
    String ledgerId,
    String currency,
    @Nullable String identityId,
    @Nullable Long precision,
    @Nullable String indicator,
    boolean trackFundLineage,
    String allocationStrategy,
    Map<String, Object> metaData,
    @Nullable Integer shardCount) {

  /** The shard counts a hot balance may have. */
  public static final Set<Integer> SHARD_COUNTS = Set.of(8, 16, 32, 64);

  /** A hot balance's shard count when {@code hot: {}} names none. */
  public static final int DEFAULT_SHARD_COUNT = 32;

  public NewBalance {
    if (precision != null && precision < 1) {
      throw new IllegalArgumentException("precision must be a positive integer");
    }
    if (shardCount != null && !SHARD_COUNTS.contains(shardCount)) {
      throw new IllegalArgumentException("shard_count must be one of 8, 16, 32, 64");
    }
    metaData = Collections.unmodifiableMap(new LinkedHashMap<>(metaData));
  }

  /** An ordinary (not hot) balance. */
  public NewBalance(
      String ledgerId,
      String currency,
      @Nullable String identityId,
      @Nullable Long precision,
      @Nullable String indicator,
      boolean trackFundLineage,
      String allocationStrategy,
      Map<String, Object> metaData) {
    this(
        ledgerId,
        currency,
        identityId,
        precision,
        indicator,
        trackFundLineage,
        allocationStrategy,
        metaData,
        null);
  }

  /** This balance as a hot one with {@code count} shards. */
  public NewBalance hot(int count) {
    return new NewBalance(
        ledgerId,
        currency,
        identityId,
        precision,
        indicator,
        trackFundLineage,
        allocationStrategy,
        metaData,
        count);
  }
}
