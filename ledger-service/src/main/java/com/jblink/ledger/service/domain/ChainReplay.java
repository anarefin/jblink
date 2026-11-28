package com.jblink.ledger.service.domain;

import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * Replays one tenant's hash chain from genesis (03 §13; Jblink {@code VerifyChain}, {@code
 * chain_worker.go:171}). Feed it the sealed rows in {@code chain_seq} order; the first link whose
 * sequence is not contiguous, whose {@code chain_prev_hash} is not the running head, or whose
 * recomputed hash differs from the stored {@code chain_hash} is the divergence. {@link #finish}
 * then checks the replayed end against the tenant's {@code chain_state}.
 */
public final class ChainReplay {

  /** One sealed row: its stored chain columns and its sealed fields. */
  public record Link(long seq, String prevHash, String hash, ChainHash.Fields fields) {}

  /**
   * The first divergence.
   *
   * @param seq the {@code chain_seq} where the chain breaks
   * @param transactionId the row there, or {@code null} when the break is in {@code chain_state}
   */
  public record Divergence(long seq, @Nullable String transactionId, String reason) {}

  private String head;
  private long lastSeq;

  public ChainReplay(String genesisHash) {
    this.head = genesisHash;
  }

  /** Checks the next link; empty when it extends the chain, which then advances. */
  public Optional<Divergence> accept(Link link) {
    String id = link.fields().transactionId();
    if (link.seq() != lastSeq + 1) {
      return broken(
          link.seq(),
          id,
          "non-contiguous chain_seq: expected " + (lastSeq + 1) + ", got " + link.seq());
    }
    if (!head.equals(link.prevHash())) {
      return broken(link.seq(), id, "chain_prev_hash does not match the running head");
    }
    if (!ChainHash.compute(head, link.fields()).equals(link.hash())) {
      return broken(link.seq(), id, "recomputed hash does not match stored chain_hash");
    }
    head = link.hash();
    lastSeq = link.seq();
    return Optional.empty();
  }

  /**
   * Checks the replayed end against {@code chain_state}'s {@code last_seq} and {@code head_hash}.
   */
  public Optional<Divergence> finish(long stateLastSeq, String stateHeadHash) {
    if (lastSeq != stateLastSeq) {
      return broken(
          Math.max(lastSeq, stateLastSeq),
          null,
          "chain ends at chain_seq " + lastSeq + " but chain_state last_seq is " + stateLastSeq);
    }
    if (!head.equals(stateHeadHash)) {
      return broken(lastSeq, null, "replayed head does not match chain_state head_hash");
    }
    return Optional.empty();
  }

  /** The last verified sequence (0 before the first link). */
  public long lastSeq() {
    return lastSeq;
  }

  /** The running head: the last verified link's hash, or genesis. */
  public String head() {
    return head;
  }

  private static Optional<Divergence> broken(long seq, @Nullable String id, String reason) {
    return Optional.of(new Divergence(seq, id, reason));
  }
}
