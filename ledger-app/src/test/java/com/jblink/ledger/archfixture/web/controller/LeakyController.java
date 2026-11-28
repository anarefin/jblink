package com.jblink.ledger.archfixture.web.controller;

import com.jblink.ledger.archfixture.persistence.entity.FakeEntity;
import com.jblink.ledger.archfixture.persistence.repository.FakeRepository;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;

/** Violates: controller uses a repository, returns entities, uses field injection. */
public class LeakyController {

  @Autowired private FakeRepository repository;

  public List<FakeEntity> list() {
    return repository.findAll();
  }
}
