package com.jblink.ledger.service;

import com.jblink.ledger.service.model.ChainReport;
import com.jblink.ledger.service.model.ChainStatus;
import java.time.Instant;

/**
 * The bound tenant's tamper-evident transaction hash chain (03 §13, 02 §2.10; Jblink {@code
 * chain_worker.go}, {@code database/chain.go}).
 */
public interface HashChainService {

  /**
   * Seals up to {@code batchSize} unsealed rows created before {@code cutoff}, in {@code id}
   * (apply) order, in one database transaction under the tenant's {@code chain_state} row lock. A
   * missing {@code chain_state} row is created at genesis first.
   *
   * @return the rows sealed; fewer than {@code batchSize} means the tenant is caught up
   */
  int seal(Instant cutoff, int batchSize);

  /** Replays the tenant's chain from genesis and reports the first divergence, if any. */
  ChainReport verify();

  /** The chain's head and its backlog of unsealed rows created before {@code cutoff}. */
  ChainStatus status(Instant cutoff);
}
