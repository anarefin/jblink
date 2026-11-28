package com.jblink.ledger.service.domain;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * How one commit of an inflight parent is shared over its inflight shadows (ticket 38; 08 §6), a
 * port of Jblink {@code splitShadowCommit} ({@code lineage_shadow.go}).
 *
 * <p>Release shadows follow the strategy the debit used: FIFO and LIFO fill the releases in their
 * posting order, PROPORTIONAL splits by each release's remaining share (rounding units go to the
 * first releases with room). A receive shadow commits what its provider's release did; any other
 * shadow (the credit shadow) commits up to the committed amount. No share exceeds what its shadow
 * still holds.
 */
public final class ShadowCommitSplit {

  /** A shadow as the split needs it: its {@code _lineage_type}, {@code _provider}, strategy. */
  public record Shadow(String lineageType, String provider, String allocation) {}

  static final String RELEASE = "release";
  static final String RECEIVE = "receive";
  static final String PROPORTIONAL = "PROPORTIONAL";

  private ShadowCommitSplit() {}

  /**
   * Each shadow's share of a commit of {@code amount}.
   *
   * @param remaining the uncommitted part of each shadow, in the order of {@code shadows}
   * @param amount the part of the parent this commit settled, in minor units
   * @return each shadow's share, in the order of {@code shadows}
   */
  public static List<BigInteger> split(
      List<Shadow> shadows, List<BigInteger> remaining, BigInteger amount) {
    if (shadows.size() != remaining.size()) {
      throw new IllegalArgumentException("one remaining amount per shadow");
    }
    int n = shadows.size();
    List<BigInteger> commits = new ArrayList<>(n);
    for (int i = 0; i < n; i++) {
      commits.add(BigInteger.ZERO);
    }
    BigInteger releaseTotal = BigInteger.ZERO;
    boolean proportional = false;
    for (int i = 0; i < n; i++) {
      if (RELEASE.equals(shadows.get(i).lineageType())) {
        releaseTotal = releaseTotal.add(remaining.get(i));
        proportional |= PROPORTIONAL.equals(shadows.get(i).allocation());
      }
    }

    Map<String, BigInteger> byProvider = new HashMap<>();
    BigInteger left = amount;
    for (int i = 0; i < n; i++) {
      Shadow s = shadows.get(i);
      if (!RELEASE.equals(s.lineageType())) {
        continue;
      }
      BigInteger take =
          proportional && releaseTotal.signum() > 0
              ? remaining.get(i).multiply(amount).divide(releaseTotal)
              : left.max(BigInteger.ZERO);
      take = take.min(remaining.get(i));
      left = left.subtract(take);
      commits.set(i, take);
      byProvider.put(s.provider(), take);
    }
    if (proportional) {
      for (int i = 0; i < n && left.signum() > 0; i++) {
        Shadow s = shadows.get(i);
        if (!RELEASE.equals(s.lineageType())) {
          continue;
        }
        BigInteger extra = remaining.get(i).subtract(commits.get(i)).min(left);
        commits.set(i, commits.get(i).add(extra));
        left = left.subtract(extra);
        byProvider.put(s.provider(), commits.get(i));
      }
    }

    for (int i = 0; i < n; i++) {
      Shadow s = shadows.get(i);
      if (RELEASE.equals(s.lineageType())) {
        continue;
      }
      BigInteger take = amount;
      if (RECEIVE.equals(s.lineageType()) && byProvider.containsKey(s.provider())) {
        take = byProvider.get(s.provider());
      }
      commits.set(i, take.min(remaining.get(i)).max(BigInteger.ZERO));
    }
    return List.copyOf(commits);
  }
}
