package com.jblink.ledger.service.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.service.domain.LineageAllocation.Allocation;
import com.jblink.ledger.service.domain.LineageAllocation.Source;
import java.math.BigInteger;
import java.time.Instant;
import java.util.List;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.IntRange;
import net.jqwik.api.constraints.LongRange;
import net.jqwik.api.constraints.Size;
import net.jqwik.api.constraints.UniqueElements;
import org.junit.jupiter.api.Test;

/**
 * 08 §6. Ports Jblink {@code lineage_test.go} {@code TestSequentialAllocation_FIFO}, {@code
 * TestCalculateAllocation} and {@code TestProportionalAllocation}; expected values are Jblink's
 * literals in minor units.
 */
class LineageAllocationTest {

  private static final Instant NOW = Instant.parse("2026-11-28T10:00:00Z");

  private static Source s(String id, long available, long hoursFromNow) {
    return new Source(id, BigInteger.valueOf(available), NOW.plusSeconds(hoursFromNow * 3600));
  }

  private static Allocation a(String id, long amount) {
    return new Allocation(id, BigInteger.valueOf(amount));
  }

  private static List<Allocation> allocate(List<Source> sources, long amount, String strategy) {
    return LineageAllocation.allocate(sources, BigInteger.valueOf(amount), strategy);
  }

  @Test
  void fifoTakesASingleSourceThatCoversTheAmount() {
    assertThat(allocate(List.of(s("shadow_1", 10000, 0)), 5000, "FIFO"))
        .containsExactly(a("shadow_1", 5000));
  }

  @Test
  void fifoUsesTheOldestSourceFirstAndThenTheNext() {
    assertThat(allocate(List.of(s("shadow_1", 3000, 0), s("shadow_2", 5000, 1)), 6000, "FIFO"))
        .containsExactly(a("shadow_1", 3000), a("shadow_2", 3000));
    assertThat(allocate(List.of(s("shadow_2", 3000, 1), s("shadow_1", 5000, 0)), 6000, "FIFO"))
        .containsExactly(a("shadow_1", 5000), a("shadow_2", 1000));
  }

  @Test
  void lifoUsesTheNewestSourceFirst() {
    List<Source> sources = List.of(s("shadow_old", 5000, -2), s("shadow_new", 3000, 0));
    assertThat(allocate(sources, 4000, "LIFO"))
        .containsExactly(a("shadow_new", 3000), a("shadow_old", 1000));
    assertThat(allocate(sources, 4000, "FIFO")).containsExactly(a("shadow_old", 4000));
    assertThat(allocate(sources, 4000, "")).first().isEqualTo(a("shadow_old", 4000));
  }

  @Test
  void nothingIsAllocatedFromNoSourcesOrForNothing() {
    assertThat(allocate(List.of(), 1000, "FIFO")).isEmpty();
    assertThat(allocate(List.of(s("shadow_1", 1000, 0)), 0, "PROPORTIONAL")).isEmpty();
    assertThat(allocate(List.of(s("shadow_1", 0, 0)), 10, "PROPORTIONAL")).isEmpty();
  }

  @Test
  void sequentialAllocationStopsAtWhatIsAvailable() {
    assertThat(allocate(List.of(s("shadow_1", 3000, 0), s("shadow_2", 2000, 1)), 9000, "FIFO"))
        .containsExactly(a("shadow_1", 3000), a("shadow_2", 2000));
  }

  @Test
  void proportionalSplitsProRataByAvailable() {
    assertThat(
            allocate(List.of(s("shadow_1", 5000, 0), s("shadow_2", 5000, 0)), 6000, "PROPORTIONAL"))
        .containsExactly(a("shadow_1", 3000), a("shadow_2", 3000));
    assertThat(
            allocate(List.of(s("shadow_1", 7500, 0), s("shadow_2", 2500, 0)), 8000, "PROPORTIONAL"))
        .containsExactly(a("shadow_1", 6000), a("shadow_2", 2000));
  }

  // 100 over 3 x 3000: floor(100 * 3000 / 9000) = 33 each, the remainder 34 to the last provider.
  @Test
  void proportionalRoundingRemainderLandsOnTheLastProvider() {
    assertThat(
            allocate(
                List.of(s("stripe", 3000, 0), s("paypal", 3000, 1), s("wise", 3000, 2)),
                100,
                "PROPORTIONAL"))
        .containsExactly(a("stripe", 33), a("paypal", 33), a("wise", 34));
  }

  @Test
  void proportionalIsCappedAtWhatIsAvailable() {
    assertThat(
            allocate(List.of(s("shadow_1", 3000, 0), s("shadow_2", 1000, 1)), 9000, "PROPORTIONAL"))
        .containsExactly(a("shadow_1", 3000), a("shadow_2", 1000));
  }

  // 2 over three sources of 1: the pro-rata shares floor to 0 and the last provider can take only
  // 1, so the rest spills to the earlier providers' headroom instead of being lost.
  @Test
  void proportionalSpillsARemainderTheLastProviderCannotHold() {
    assertThat(
            allocate(
                List.of(s("shadow_1", 1, 0), s("shadow_2", 1, 1), s("shadow_3", 1, 2)),
                2,
                "PROPORTIONAL"))
        .containsExactly(a("shadow_1", 1), a("shadow_3", 1));
  }

  @Property
  void allocationsSumToTheDebitCappedAtAvailableAndNeverExceedASource(
      @ForAll @Size(min = 1, max = 6) @UniqueElements
          List<@IntRange(min = 1, max = 500) Integer> ids,
      @ForAll @LongRange(min = 0, max = 1_000_000) long seed,
      @ForAll @LongRange(min = 1, max = 2_000_000) long amount,
      @ForAll("strategies") String strategy) {
    java.util.Random random = new java.util.Random(seed);
    List<Source> sources =
        ids.stream().map(id -> s("shadow_" + id, 1 + random.nextInt(500_000), id)).toList();
    BigInteger available =
        sources.stream().map(Source::available).reduce(BigInteger.ZERO, BigInteger::add);

    List<Allocation> result = allocate(sources, amount, strategy);

    BigInteger total =
        result.stream().map(Allocation::amount).reduce(BigInteger.ZERO, BigInteger::add);
    assertThat(total).isEqualTo(available.min(BigInteger.valueOf(amount)));
    for (Allocation allocation : result) {
      Source source =
          sources.stream()
              .filter(x -> x.id().equals(allocation.sourceId()))
              .findFirst()
              .orElseThrow();
      assertThat(allocation.amount()).isPositive().isLessThanOrEqualTo(source.available());
    }
  }

  @net.jqwik.api.Provide
  net.jqwik.api.Arbitrary<String> strategies() {
    return net.jqwik.api.Arbitraries.of("FIFO", "LIFO", "PROPORTIONAL");
  }
}
