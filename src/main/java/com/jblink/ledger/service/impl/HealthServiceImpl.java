package com.jblink.ledger.service.impl;

import com.jblink.ledger.persistence.repository.DatabaseHealthRepository;
import com.jblink.ledger.service.HealthService;
import com.jblink.ledger.service.model.HealthStatus;
import org.springframework.stereotype.Service;

@Service
public class HealthServiceImpl implements HealthService {

  private final DatabaseHealthRepository databaseHealthRepository;

  public HealthServiceImpl(DatabaseHealthRepository databaseHealthRepository) {
    this.databaseHealthRepository = databaseHealthRepository;
  }

  @Override
  public HealthStatus databaseHealth() {
    return databaseHealthRepository.isReachable() ? HealthStatus.UP : HealthStatus.DOWN;
  }
}
