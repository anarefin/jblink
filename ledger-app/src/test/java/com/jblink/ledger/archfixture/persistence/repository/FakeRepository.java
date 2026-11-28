package com.jblink.ledger.archfixture.persistence.repository;

import com.jblink.ledger.archfixture.persistence.entity.FakeEntity;
import java.util.List;

public class FakeRepository {
  public List<FakeEntity> findAll() {
    return List.of();
  }
}
