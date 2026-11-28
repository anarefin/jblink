package com.jblink.ledger.archfixture.service;

import com.jblink.ledger.archfixture.web.dto.FloatDto;

/** Violates: service depends on web. */
public class LeakyService {
  public FloatDto toDto() {
    return new FloatDto(1f);
  }
}
