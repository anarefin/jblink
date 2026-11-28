package com.jblink.ledger.archfixture.persistence;

import com.jblink.ledger.archfixture.service.domain.SpringAwareDomain;

/** Violates: persistence depends on service. */
public class LeakyPersistence {
  public SpringAwareDomain domain() {
    return new SpringAwareDomain();
  }
}
