package com.jblink.ledger.archfixture.service.impl;

import com.jblink.ledger.archfixture.persistence.entity.FakeEntity;
import com.jblink.ledger.archfixture.persistence.repository.FakeRepository;
import java.util.List;
import org.springframework.transaction.annotation.Transactional;

/** Violates: reads a tenant table outside a transaction (07 §2). */
public class UntransactionalService {

  private final FakeRepository repository = new FakeRepository();

  public List<FakeEntity> leaky() {
    return repository.findAll();
  }

  @Transactional
  public List<FakeEntity> fine() {
    return repository.findAll();
  }
}
