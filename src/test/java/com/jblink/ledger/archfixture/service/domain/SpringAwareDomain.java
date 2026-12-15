package com.jblink.ledger.archfixture.service.domain;

import org.springframework.util.Assert;

/** Violates: domain logic depends on Spring. */
public class SpringAwareDomain {
  public void check(Object value) {
    Assert.notNull(value, "value");
  }
}
