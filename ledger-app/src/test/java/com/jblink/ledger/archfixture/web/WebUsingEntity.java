package com.jblink.ledger.archfixture.web;

import com.jblink.ledger.archfixture.persistence.entity.FakeEntity;

/** Violates: web depends on persistence. */
public class WebUsingEntity {
  public FakeEntity entity() {
    return new FakeEntity();
  }
}
