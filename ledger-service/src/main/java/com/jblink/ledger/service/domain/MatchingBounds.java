package com.jblink.ledger.service.domain;

import com.jblink.ledger.service.model.MatchingCriterion;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * The candidate pre-filter of one external item (08 §5.3), a port of Jblink {@code
 * calculateMatchingBounds}: the widest amount and date ranges any rule's {@code equals} criteria
 * allow, and the external currency. Unlike Jblink, a bound is dropped when some rule has no such
 * criterion, because that rule may match outside it; the rules are still evaluated on every
 * candidate, so the bounds only narrow the query.
 *
 * @param currency the external currency; {@code null} when blank or {@link ReconItem#MIXED}
 */
public record MatchingBounds(
    @Nullable BigDecimal minAmount,
    @Nullable BigDecimal maxAmount,
    @Nullable Instant minDate,
    @Nullable Instant maxDate,
    @Nullable String currency) {

  private static final BigDecimal NANOS_PER_SECOND = BigDecimal.valueOf(1_000_000_000L);

  /** The bounds {@code rules} allow around {@code external}. */
  public static MatchingBounds of(ReconItem external, List<List<MatchingCriterion>> rules) {
    BigDecimal minAmount = null;
    BigDecimal maxAmount = null;
    Instant minDate = null;
    Instant maxDate = null;
    boolean everyRuleHasAmount = !rules.isEmpty();
    boolean everyRuleHasDate = !rules.isEmpty();
    for (List<MatchingCriterion> rule : rules) {
      BigDecimal amountDrift = null;
      BigDecimal dateDrift = null;
      for (MatchingCriterion c : rule) {
        if (!c.operator().equals("equals")) {
          continue;
        }
        BigDecimal given = c.allowableDrift();
        BigDecimal d = given == null ? BigDecimal.ZERO : given;
        if (c.field().equals("amount")) {
          // Several amount criteria in one rule must all pass: the narrowest one bounds it.
          amountDrift = amountDrift == null ? d : amountDrift.min(d);
        } else if (c.field().equals("date")) {
          dateDrift = dateDrift == null ? d : dateDrift.min(d);
        }
      }
      if (amountDrift == null) {
        everyRuleHasAmount = false;
      } else {
        BigDecimal delta = external.amount().abs().multiply(amountDrift);
        BigDecimal low = external.amount().subtract(delta);
        BigDecimal high = external.amount().add(delta);
        minAmount = minAmount == null ? low : minAmount.min(low);
        maxAmount = maxAmount == null ? high : maxAmount.max(high);
      }
      if (dateDrift == null) {
        everyRuleHasDate = false;
      } else {
        long nanos =
            dateDrift.multiply(NANOS_PER_SECOND).setScale(0, RoundingMode.CEILING).longValue();
        Instant low = external.date().minusNanos(nanos);
        Instant high = external.date().plusNanos(nanos);
        minDate = minDate == null || low.isBefore(minDate) ? low : minDate;
        maxDate = maxDate == null || high.isAfter(maxDate) ? high : maxDate;
      }
    }
    String currency = external.currency();
    return new MatchingBounds(
        everyRuleHasAmount ? minAmount : null,
        everyRuleHasAmount ? maxAmount : null,
        everyRuleHasDate ? minDate : null,
        everyRuleHasDate ? maxDate : null,
        currency.isBlank() || ReconItem.MIXED.equals(currency) ? null : currency);
  }
}
