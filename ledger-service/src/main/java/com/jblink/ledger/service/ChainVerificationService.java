package com.jblink.ledger.service;

import com.jblink.ledger.service.model.ChainReport;

/**
 * {@code verify-chain} (03 §13, 09 §5) for the platform admin: the CLI command and the admin
 * endpoint.
 */
public interface ChainVerificationService {

  /** Replays the ledger's hash chain from genesis and reports the first divergence, if any. */
  ChainReport verify();
}
