package com.jblink.ledger.service.impl;

import com.jblink.ledger.service.ChainVerificationService;
import com.jblink.ledger.service.HashChainService;
import com.jblink.ledger.service.model.ChainReport;
import org.springframework.stereotype.Service;

/** {@code verify-chain} (03 §13, 09 §5). Logs carry only ids and sequences. */
@Service
public class ChainVerificationServiceImpl implements ChainVerificationService {

  private final HashChainService chain;

  public ChainVerificationServiceImpl(HashChainService chain) {
    this.chain = chain;
  }

  @Override
  public ChainReport verify() {
    return chain.verify();
  }
}
