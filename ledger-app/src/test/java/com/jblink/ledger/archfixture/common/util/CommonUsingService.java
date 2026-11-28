package com.jblink.ledger.archfixture.common.util;

import com.jblink.ledger.archfixture.service.LeakyService;

/** Violates: common depends on another ledger layer. */
public class CommonUsingService {
  public LeakyService service() {
    return new LeakyService();
  }
}
