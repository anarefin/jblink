package com.jblink.ledger.service.domain;

import com.jblink.ledger.service.model.MatchingCriterion;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;

/**
 * Rule evaluation (08 §5.2), a port of Jblink {@code reconciliation.go} {@code matchesRules},
 * {@code matchesGroupAmount}, {@code matchesGroupDate}, {@code matchesString}, {@code partialMatch}
 * and {@code matchesCurrency}. A rule is a list of criteria; it matches when <b>all</b> its
 * criteria pass, and a rule set matches when <b>any</b> rule does. An empty rule matches vacuously,
 * as in Jblink (validation refuses one before it is stored).
 *
 * <ul>
 *   <li>amount {@code equals}: {@code |ext − int| ≤ drift × |ext|} (ticket 36: drift is relative to
 *       the external amount); {@code greater_than}/{@code less_than}: {@code ext > int} / {@code
 *       ext < int}
 *   <li>date {@code equals}: {@code |ext − int| ≤ drift} seconds, sub-second exact; {@code
 *       greater_than}/{@code less_than}: the external date is strictly after/before
 *   <li>text {@code equals}: case-insensitive equality of any external part with any internal part
 *       (group parts are kept apart instead of joined with {@code " | "})
 *   <li>text {@code contains}: either part contains the other (case-insensitive), else a
 *       Levenshtein distance of at most {@code floor(longer length × drift / 100)}
 *   <li>currency: as text, but a {@link ReconItem#MIXED} side always passes
 * </ul>
 *
 * Any other field/operator pair fails closed.
 */
public final class ReconciliationMatcher {

  private static final BigDecimal NANOS_PER_SECOND = BigDecimal.valueOf(1_000_000_000L);
  private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

  private ReconciliationMatcher() {}

  /** Whether {@code external} matches {@code internal} under any of {@code rules}. */
  public static boolean matches(
      ReconItem external, ReconItem internal, List<List<MatchingCriterion>> rules) {
    for (List<MatchingCriterion> rule : rules) {
      if (rule.stream().allMatch(c -> criterion(external, internal, c))) {
        return true;
      }
    }
    return false;
  }

  private static boolean criterion(ReconItem ext, ReconItem in, MatchingCriterion c) {
    return switch (c.field()) {
      case "amount" -> amount(ext.amount(), in.amount(), c);
      case "date" -> date(ext.date(), in.date(), c);
      case "description" -> text(ext.descriptions(), in.descriptions(), c);
      case "reference" -> text(ext.references(), in.references(), c);
      case "currency" ->
          ReconItem.MIXED.equals(ext.currency())
              || ReconItem.MIXED.equals(in.currency())
              || text(List.of(ext.currency()), List.of(in.currency()), c);
      default -> false;
    };
  }

  private static boolean amount(BigDecimal ext, BigDecimal in, MatchingCriterion c) {
    return switch (c.operator()) {
      case "equals" -> ext.subtract(in).abs().compareTo(ext.abs().multiply(drift(c))) <= 0;
      case "greater_than" -> ext.compareTo(in) > 0;
      case "less_than" -> ext.compareTo(in) < 0;
      default -> false;
    };
  }

  private static boolean date(Instant ext, Instant in, MatchingCriterion c) {
    return switch (c.operator()) {
      case "equals" -> {
        BigDecimal nanos = new BigDecimal(Duration.between(in, ext).abs().toNanos());
        yield nanos.compareTo(drift(c).multiply(NANOS_PER_SECOND)) <= 0;
      }
      case "greater_than" -> ext.isAfter(in);
      case "less_than" -> ext.isBefore(in);
      default -> false;
    };
  }

  private static boolean text(List<String> ext, List<String> in, MatchingCriterion c) {
    return switch (c.operator()) {
      case "equals" -> ext.stream().anyMatch(e -> in.stream().anyMatch(e::equalsIgnoreCase));
      case "contains" -> {
        BigDecimal drift = drift(c);
        yield ext.stream().anyMatch(e -> in.stream().anyMatch(i -> similar(e, i, drift)));
      }
      default -> false;
    };
  }

  /**
   * The most code points of each text that {@code contains} compares (the width of the {@code
   * reference} column): statement fields may be far longer, and comparing them in full would make
   * every pair cost the product of their lengths.
   */
  static final int MAX_COMPARED = 255;

  /**
   * Jblink {@code partialMatch} over the first {@value #MAX_COMPARED} code points of each text:
   * containment either way, else a Levenshtein distance of at most {@code floor(longer length ×
   * drift / 100)}, computed only within that bound.
   */
  static boolean similar(String a, String b, BigDecimal driftPercent) {
    String x = clip(a).toLowerCase(Locale.ROOT);
    String y = clip(b).toLowerCase(Locale.ROOT);
    if (x.contains(y) || y.contains(x)) {
      return true;
    }
    int[] p = x.codePoints().toArray();
    int[] q = y.codePoints().toArray();
    int allowed =
        BigDecimal.valueOf(Math.max(p.length, q.length))
            .multiply(driftPercent)
            .divideToIntegralValue(HUNDRED)
            .intValue();
    if (Math.abs(p.length - q.length) > allowed) {
      return false;
    }
    return boundedLevenshtein(p, q, allowed) <= allowed;
  }

  private static String clip(String s) {
    return s.codePointCount(0, s.length()) <= MAX_COMPARED
        ? s
        : s.substring(0, s.offsetByCodePoints(0, MAX_COMPARED));
  }

  /**
   * The edit distance of {@code a} and {@code b} (insertions, deletions and substitutions of cost
   * 1, over code points) when it is at most {@code bound}; otherwise some value above {@code
   * bound}. Only the diagonal band of width {@code bound} is computed, and the scan stops as soon
   * as a whole row exceeds it.
   */
  static int boundedLevenshtein(int[] a, int[] b, int bound) {
    if (Math.abs(a.length - b.length) > bound) {
      return bound + 1;
    }
    int over = bound + 1;
    int[] prev = new int[b.length + 1];
    int[] cur = new int[b.length + 1];
    for (int j = 0; j <= b.length; j++) {
      prev[j] = j <= bound ? j : over;
    }
    for (int i = 1; i <= a.length; i++) {
      int from = Math.max(1, i - bound);
      int to = Math.min(b.length, i + bound);
      cur[0] = i <= bound ? i : over;
      if (from > 1) {
        cur[from - 1] = over;
      }
      int rowMin = cur[0];
      for (int j = from; j <= to; j++) {
        int cost = a[i - 1] == b[j - 1] ? 0 : 1;
        int v = Math.min(Math.min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost);
        cur[j] = Math.min(v, over);
        rowMin = Math.min(rowMin, cur[j]);
      }
      if (to < b.length) {
        cur[to + 1] = over;
      }
      if (rowMin > bound) {
        return over;
      }
      int[] t = prev;
      prev = cur;
      cur = t;
    }
    return prev[b.length];
  }

  private static BigDecimal drift(MatchingCriterion c) {
    BigDecimal d = c.allowableDrift();
    return d == null ? BigDecimal.ZERO : d;
  }
}
