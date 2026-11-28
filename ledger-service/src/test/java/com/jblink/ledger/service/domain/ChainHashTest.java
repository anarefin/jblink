package com.jblink.ledger.service.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;

/**
 * Ports Jblink {@code model/chain_test.go} ({@code TestComputeChainHash}). The expected hashes were
 * produced by Jblink's {@code ComputeChainHash} algorithm ({@code model/chain.go:53}) run in Go, so
 * the byte format ({@code |} separators, empty strings for NULL, RFC 3339 nano UTC) is pinned.
 */
class ChainHashTest {

  static final Instant AT = Instant.parse("2026-01-02T03:04:05Z");
  static final ChainHash.Fields ROW =
      new ChainHash.Fields(
          "txn_1", "bln_a", "bln_b", "100", "10000", "USD", "APPLIED", "ref_1", AT);

  @Test
  void theGenesisHashIsSixtyFourZeros() {
    assertThat(ChainHash.GENESIS).hasSize(64).matches("0{64}");
  }

  @Test
  void matchesJblinkVectorFromGenesis() {
    assertThat(ChainHash.compute(ChainHash.GENESIS, ROW))
        .isEqualTo("52d9d82497b0850917fc358c57edef9c6aef97ce749e3f093404ebe6e855cd8e");
  }

  // "prev hash changes the result"
  @Test
  void thePreviousHashChangesTheResult() {
    assertThat(ChainHash.compute("ffff", ROW))
        .isEqualTo("3d36de2e92a7b2ef3d032dd3002d1e5d3dfaaba3c58793ba55978e7b02f90761");
  }

  // Go RFC3339Nano trims trailing zeros of the fraction; a NULL column is an empty string.
  @Test
  void fractionalSecondsAreTrimmedAndNullColumnsAreEmpty() {
    ChainHash.Fields row =
        new ChainHash.Fields(
            "txn_1",
            "bln_a",
            null,
            "100.5",
            "10050",
            "USD",
            "APPLIED",
            "ref_1",
            Instant.parse("2026-01-02T03:04:05.123400Z"));
    assertThat(ChainHash.rfc3339Nano(row.createdAt())).isEqualTo("2026-01-02T03:04:05.1234Z");
    assertThat(ChainHash.compute(ChainHash.GENESIS, row))
        .isEqualTo("96c2abf0b9a2542feca4c8d32f98f6f10daa112eac18d2fd410ee00f37f1efb3");
  }

  @Test
  void wholeSecondsHaveNoFraction() {
    assertThat(ChainHash.rfc3339Nano(AT)).isEqualTo("2026-01-02T03:04:05Z");
    assertThat(ChainHash.rfc3339Nano(Instant.parse("2026-01-02T03:04:05.000000001Z")))
        .isEqualTo("2026-01-02T03:04:05.000000001Z");
  }

  // "any field change changes the result"
  @Test
  void anyFieldChangeChangesTheResult() {
    ChainHash.Fields tampered =
        new ChainHash.Fields(
            "txn_1", "bln_a", "bln_b", "200", "10000", "USD", "APPLIED", "ref_1", AT);
    assertThat(ChainHash.compute(ChainHash.GENESIS, tampered))
        .isNotEqualTo(ChainHash.compute(ChainHash.GENESIS, ROW));
  }

  // "timezone-normalized": an Instant has no zone, and the format is always UTC.
  @Test
  void theSameInstantInAnotherZoneHashesTheSame() {
    Instant lagos = AT.atZone(ZoneId.of("Africa/Lagos")).toInstant();
    assertThat(ChainHash.compute(ChainHash.GENESIS, ROW.withCreatedAt(lagos)))
        .isEqualTo("52d9d82497b0850917fc358c57edef9c6aef97ce749e3f093404ebe6e855cd8e");
  }
}
