package com.jblink.ledger.archfixture.service.impl;

import com.jblink.ledger.archfixture.persistence.entity.FakeEntity;
import com.jblink.ledger.archfixture.persistence.repository.FakeRepository;
import java.util.List;
import org.springframework.transaction.annotation.Transactional;

/** Complies: a class-level @Transactional covers every method. */
@Transactional
public class TransactionalClassService {

  private final FakeRepository repository = new FakeRepository();

  public List<FakeEntity> all() {
    return repository.findAll();
  }
}
