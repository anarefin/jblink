package com.jblink.ledger.service.domain;

import java.math.BigInteger;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * How a debit from a lineage-tracked balance is spread over its providers' shadow balances (08 §6,
 * a port of Jblink {@code lineage_allocation.go calculateAllocation}), in integer minor units.
 *
 * <ul>
 *   <li>{@code FIFO} (also the default): oldest mapping first, each source drained before the next.
 *   <li>{@code LIFO}: newest mapping first.
 *   <li>{@code PROPORTIONAL}: {@code floor(amount × available / total)} per source in the given
 *       order, the amount capped at the total available, the remainder to the last provider. Unlike
 *       Jblink, a remainder the last provider cannot hold spills over the earlier providers'
 *       headroom in order, so the allocations always add up to {@code min(amount, total
 *       available)}.
 * </ul>
 *
 * No allocation exceeds its source's available amount, and zero allocations are left out.
 */
public final class LineageAllocation {

  public static final String FIFO = "FIFO";
  public static final String LIFO = "LIFO";
  public static final String PROPORTIONAL = "PROPORTIONAL";

  /** A provider's shadow balance with what is still available in it. */
  public record Source(String id, BigInteger available, Instant createdAt) {}

  /** What is taken from one source. */
  public record Allocation(String sourceId, BigInteger amount) {}

  private LineageAllocation() {}

  /**
   * Allocates {@code amount} over {@code sources} (given oldest first; ties keep their order) by
   * {@code strategy}.
   */
  public static List<Allocation> allocate(
      List<Source> sources, BigInteger amount, String strategy) {
    List<Source> usable = sources.stream().filter(s -> s.available().signum() > 0).toList();
    if (usable.isEmpty() || amount.signum() <= 0) {
      return List.of();
    }
    return switch (strategy) {
      case LIFO ->
          sequential(
              usable.stream().sorted(Comparator.comparing(Source::createdAt).reversed()).toList(),
              amount);
      case PROPORTIONAL -> proportional(usable, amount);
      default ->
          sequential(
              usable.stream().sorted(Comparator.comparing(Source::createdAt)).toList(), amount);
    };
  }

  private static List<Allocation> sequential(List<Source> ordered, BigInteger amount) {
    List<Allocation> result = new ArrayList<>();
    BigInteger remaining = amount;
    for (Source source : ordered) {
      if (remaining.signum() <= 0) {
        break;
      }
      BigInteger take = source.available().min(remaining);
      result.add(new Allocation(source.id(), take));
      remaining = remaining.subtract(take);
    }
    return List.copyOf(result);
  }

  private static List<Allocation> proportional(List<Source> sources, BigInteger amount) {
    BigInteger total =
        sources.stream().map(Source::available).reduce(BigInteger.ZERO, BigInteger::add);
    BigInteger effective = amount.min(total);
    Map<String, BigInteger> taken = new LinkedHashMap<>();
    BigInteger remaining = effective;
    for (int i = 0; i < sources.size(); i++) {
      Source source = sources.get(i);
      BigInteger share =
          i == sources.size() - 1
              ? remaining
              : effective.multiply(source.available()).divide(total);
      share = share.min(source.available());
      taken.put(source.id(), share);
      remaining = remaining.subtract(share);
    }
    for (Source source : sources) {
      if (remaining.signum() <= 0) {
        break;
      }
      BigInteger already = taken.getOrDefault(source.id(), BigInteger.ZERO);
      BigInteger extra = source.available().subtract(already).min(remaining);
      if (extra.signum() > 0) {
        taken.put(source.id(), already.add(extra));
        remaining = remaining.subtract(extra);
      }
    }
    List<Allocation> result = new ArrayList<>();
    taken.forEach((id, value) -> {
      if (value.signum() > 0) {
        result.add(new Allocation(id, value));
      }
    });
    return List.copyOf(result);
  }
}
