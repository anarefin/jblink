package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.persistence.repository.ChainRepository;
import com.jblink.ledger.service.HashChainService;
import com.jblink.ledger.service.domain.ChainHash;
import com.jblink.ledger.service.domain.ChainReplay;
import com.jblink.ledger.service.model.ChainReport;
import com.jblink.ledger.service.model.ChainStatus;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The bound tenant's hash chain (03 §13; Jblink {@code ChainPendingTransactions}, {@code
 * VerifyChain}). A sealing batch locks the tenant's {@code chain_state} row {@code FOR UPDATE}, so
 * a second sealer of the same tenant waits and then reads the advanced head: two sealers never
 * assign the same {@code chain_seq} (also guarded by the unique {@code (tenant_id, chain_seq)}
 * index) and never fork the chain. Verification replays from genesis in one REPEATABLE READ
 * snapshot, so the rows and {@code chain_state} agree.
 */
@Service
@Transactional
public class HashChainServiceImpl implements HashChainService {

  static final int VERIFY_PAGE = 1000;

  private final ChainRepository chain;

  public HashChainServiceImpl(ChainRepository chain) {
    this.chain = chain;
  }

  @Override
  @Transactional
  public int seal(Instant cutoff, int batchSize) {
    if (batchSize < 1) {
      throw new IllegalArgumentException("batch size must be >= 1");
    }
    ChainRepository.State state = lockState();
    List<ChainRepository.Unsealed> rows = chain.unsealed(cutoff, batchSize);
    if (rows.isEmpty()) {
      return 0;
    }
    long seq = state.lastSeq();
    String head = state.headHash();
    List<ChainRepository.Link> links = new ArrayList<>(rows.size());
    for (ChainRepository.Unsealed row : rows) {
      String hash = ChainHash.compute(head, fields(row.fields()));
      seq++;
      links.add(new ChainRepository.Link(row.id(), seq, head, hash));
      head = hash;
    }
    int written = chain.seal(links);
    if (written != links.size()) {
      throw new IllegalStateException(
          "sealed " + written + " of " + links.size() + " rows: a row was sealed concurrently");
    }
    chain.advance(seq, head);
    return written;
  }

  @Override
  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public ChainReport verify() {
    String tenant = TenantContext.require();
    Optional<ChainRepository.State> found = chain.state();
    String genesis = found.map(ChainRepository.State::genesisHash).orElse(ChainHash.GENESIS);
    ChainReplay replay = new ChainReplay(genesis);
    for (long after = 0; ; ) {
      List<ChainRepository.Sealed> page = chain.sealedAfter(after, VERIFY_PAGE);
      for (ChainRepository.Sealed row : page) {
        Optional<ChainReplay.Divergence> broken =
            replay.accept(
                new ChainReplay.Link(row.seq(), row.prevHash(), row.hash(), fields(row.fields())));
        if (broken.isPresent()) {
          return broken(tenant, replay, broken.get());
        }
        after = row.seq();
      }
      if (page.size() < VERIFY_PAGE) {
        break;
      }
    }
    long stateSeq = found.map(ChainRepository.State::lastSeq).orElse(0L);
    String stateHead = found.map(ChainRepository.State::headHash).orElse(genesis);
    Optional<ChainReplay.Divergence> end = replay.finish(stateSeq, stateHead);
    if (end.isPresent()) {
      return broken(tenant, replay, end.get());
    }
    return new ChainReport(tenant, true, replay.lastSeq(), replay.head(), null, null, null);
  }

  @Override
  @Transactional(readOnly = true)
  public ChainStatus status(Instant cutoff) {
    String tenant = TenantContext.require();
    Optional<ChainRepository.State> state = chain.state();
    return new ChainStatus(
        tenant,
        state.map(ChainRepository.State::lastSeq).orElse(0L),
        state.map(ChainRepository.State::updatedAt).orElse(Instant.EPOCH),
        chain.backlog(cutoff));
  }

  /** 02 §4: a tenant created before ticket 32 has no row yet; create it at genesis, then lock. */
  private ChainRepository.State lockState() {
    Optional<ChainRepository.State> state = chain.lockState();
    if (state.isPresent()) {
      return state.get();
    }
    chain.ensureState(TenantContext.require());
    return chain
        .lockState()
        .orElseThrow(() -> new IllegalStateException("chain_state row could not be created"));
  }

  private static ChainReport broken(
      String tenant, ChainReplay replay, ChainReplay.Divergence divergence) {
    return new ChainReport(
        tenant,
        false,
        replay.lastSeq(),
        replay.head(),
        divergence.seq(),
        divergence.transactionId(),
        divergence.reason());
  }

  private static ChainHash.Fields fields(ChainRepository.Fields f) {
    return new ChainHash.Fields(
        f.transactionId(),
        f.source(),
        f.destination(),
        f.amount(),
        f.preciseAmount(),
        f.currency(),
        f.status(),
        f.reference(),
        f.createdAt());
  }
}
