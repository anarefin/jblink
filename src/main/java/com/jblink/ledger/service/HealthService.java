package com.jblink.ledger.service;

import com.jblink.ledger.service.model.HealthStatus;

/** Reports whether the service can reach the infrastructure it cannot run without. */
public interface HealthService {

  /** {@link HealthStatus#UP} while the database answers, {@link HealthStatus#DOWN} otherwise. */
  HealthStatus databaseHealth();
}
