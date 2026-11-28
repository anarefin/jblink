package com.jblink.ledger.service.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Ports Jblink {@code chain_worker_test.go} {@code TestVerifyChain} ({@code VerifyChain}, {@code
 * chain_worker.go:171}). The three heads were produced by Jblink's algorithm run in Go.
 */
class ChainReplayTest {

  static final Instant AT = Instant.parse("2026-01-01T00:00:00Z");
  static final List<String> HEADS =
      List.of(
          "825587d75c6fbdd4d401c7b856185dd47a73b1000976e83d066b87d365ccc944",
          "0730f25ec9b81c2dd5cbaec125935c636d5d477f2591d9beaebc514ff3991fc3",
          "ba6fbc7b28d149b2b98c3229bc97e2e65185afe8c87fafdd6d6319bce9e48f1a");

  static List<ChainReplay.Link> chain() {
    List<ChainHash.Fields> rows =
        List.of(
            new ChainHash.Fields("t1", "a", "b", "10", "1000", "USD", "APPLIED", "r1", AT),
            new ChainHash.Fields("t2", "b", "c", "20", "2000", "USD", "APPLIED", "r2", AT),
            new ChainHash.Fields("t3", "c", "d", "30", "3000", "USD", "APPLIED", "r3", AT));
    List<ChainReplay.Link> links = new ArrayList<>();
    String prev = ChainHash.GENESIS;
    for (int i = 0; i < rows.size(); i++) {
      links.add(new ChainReplay.Link(i + 1, prev, HEADS.get(i), rows.get(i)));
      prev = HEADS.get(i);
    }
    return links;
  }

  static Optional<ChainReplay.Divergence> replay(
      List<ChainReplay.Link> links, long stateSeq, String stateHead) {
    ChainReplay replay = new ChainReplay(ChainHash.GENESIS);
    for (ChainReplay.Link link : links) {
      Optional<ChainReplay.Divergence> broken = replay.accept(link);
      if (broken.isPresent()) {
        return broken;
      }
    }
    return replay.finish(stateSeq, stateHead);
  }

  // "intact chain verifies"
  @Test
  void anIntactChainVerifiesToItsHead() {
    ChainReplay replay = new ChainReplay(ChainHash.GENESIS);
    for (ChainReplay.Link link : chain()) {
      assertThat(replay.accept(link)).isEmpty();
    }
    assertThat(replay.finish(3, HEADS.get(2))).isEmpty();
    assertThat(replay.lastSeq()).isEqualTo(3);
    assertThat(replay.head()).isEqualTo(HEADS.get(2));
  }

  @Test
  void anEmptyChainVerifiesAtGenesis() {
    ChainReplay replay = new ChainReplay(ChainHash.GENESIS);
    assertThat(replay.finish(0, ChainHash.GENESIS)).isEmpty();
    assertThat(replay.lastSeq()).isZero();
    assertThat(replay.head()).isEqualTo(ChainHash.GENESIS);
  }

  // "tampered hash is caught"
  @Test
  void aTamperedStoredHashIsCaughtAtItsRow() {
    List<ChainReplay.Link> bad = new ArrayList<>(chain());
    ChainReplay.Link two = bad.get(1);
    bad.set(1, new ChainReplay.Link(2, two.prevHash(), "f".repeat(64), two.fields()));

    assertThat(replay(bad, 3, HEADS.get(2)))
        .hasValueSatisfying(d -> {
          assertThat(d.seq()).isEqualTo(2);
          assertThat(d.transactionId()).isEqualTo("t2");
          assertThat(d.reason()).contains("recomputed hash");
        });
  }

  @Test
  void aTamperedColumnIsCaughtAtItsRow() {
    List<ChainReplay.Link> bad = new ArrayList<>(chain());
    ChainReplay.Link two = bad.get(1);
    ChainHash.Fields f = two.fields();
    bad.set(
        1,
        new ChainReplay.Link(
            2,
            two.prevHash(),
            two.hash(),
            new ChainHash.Fields(
                f.transactionId(),
                f.source(),
                f.destination(),
                "2000",
                f.preciseAmount(),
                f.currency(),
                f.status(),
                f.reference(),
                f.createdAt())));

    assertThat(replay(bad, 3, HEADS.get(2)))
        .hasValueSatisfying(d -> assertThat(d.transactionId()).isEqualTo("t2"));
  }

  // "non-contiguous seq is caught"
  @Test
  void aNonContiguousSequenceIsCaught() {
    List<ChainReplay.Link> bad = new ArrayList<>(chain());
    ChainReplay.Link two = bad.get(1);
    bad.set(1, new ChainReplay.Link(99, two.prevHash(), two.hash(), two.fields()));

    assertThat(replay(bad, 3, HEADS.get(2)))
        .hasValueSatisfying(d -> {
          assertThat(d.seq()).isEqualTo(99);
          assertThat(d.reason()).contains("non-contiguous");
        });
  }

  @Test
  void aBrokenPreviousLinkIsCaught() {
    List<ChainReplay.Link> bad = new ArrayList<>(chain());
    ChainReplay.Link three = bad.get(2);
    bad.set(2, new ChainReplay.Link(3, "e".repeat(64), three.hash(), three.fields()));

    assertThat(replay(bad, 3, HEADS.get(2)))
        .hasValueSatisfying(d -> {
          assertThat(d.seq()).isEqualTo(3);
          assertThat(d.transactionId()).isEqualTo("t3");
          assertThat(d.reason()).contains("chain_prev_hash");
        });
  }

  @Test
  void aChainStateHeadThatDisagreesIsCaught() {
    assertThat(replay(chain(), 3, "d".repeat(64)))
        .hasValueSatisfying(d -> {
          assertThat(d.seq()).isEqualTo(3);
          assertThat(d.reason()).contains("head_hash");
        });
  }

  @Test
  void aChainShorterThanItsStateIsCaught() {
    assertThat(replay(chain().subList(0, 2), 3, HEADS.get(2)))
        .hasValueSatisfying(d -> {
          assertThat(d.seq()).isEqualTo(3);
          assertThat(d.reason()).contains("last_seq");
        });
  }
}
