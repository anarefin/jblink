package com.jblink.ledger.service.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * One side of a reconciliation comparison (08 §5.3): a single external or internal transaction, or
 * a group of them. A group's amount is the sum, its date the earliest, its currency the one
 * currency of every member or {@value #MIXED}, and its descriptions and references every member's
 * (Jblink {@code matchesGroup}, which joins them with {@code " | "}).
 *
 * @param amount major units, exact
 * @param memberIds the transaction ids this item stands for, in order
 */
public record ReconItem(
    List<String> memberIds,
    BigDecimal amount,
    Instant date,
    String currency,
    List<String> descriptions,
    List<String> references) {

  /** The currency of a group whose members do not share one. */
  public static final String MIXED = "MIXED";

  public ReconItem {
    memberIds = List.copyOf(memberIds);
    descriptions = List.copyOf(descriptions);
    references = List.copyOf(references);
  }

  /** One transaction; a missing text is {@code ""}. */
  public static ReconItem single(
      String id,
      BigDecimal amount,
      Instant date,
      String currency,
      String description,
      String reference) {
    return new ReconItem(
        List.of(id), amount, date, currency, List.of(description), List.of(reference));
  }

  /**
   * The group of {@code members} (at least one).
   *
   * @throws IllegalArgumentException when {@code members} is empty
   */
  public static ReconItem group(List<ReconItem> members) {
    if (members.isEmpty()) {
      throw new IllegalArgumentException("a group needs at least one member");
    }
    List<String> ids = new ArrayList<>();
    List<String> descriptions = new ArrayList<>();
    List<String> references = new ArrayList<>();
    Set<String> currencies = new LinkedHashSet<>();
    BigDecimal sum = BigDecimal.ZERO;
    Instant earliest = members.getFirst().date();
    for (ReconItem m : members) {
      ids.addAll(m.memberIds());
      descriptions.addAll(m.descriptions());
      references.addAll(m.references());
      currencies.add(m.currency());
      sum = sum.add(m.amount());
      if (m.date().isBefore(earliest)) {
        earliest = m.date();
      }
    }
    String currency = currencies.size() == 1 ? currencies.iterator().next() : MIXED;
    return new ReconItem(ids, sum, earliest, currency, descriptions, references);
  }
}
