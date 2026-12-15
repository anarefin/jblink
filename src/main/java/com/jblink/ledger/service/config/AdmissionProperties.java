package com.jblink.ledger.service.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code ledger.admission.*} (07 §3).
 *
 * @param maxPending once the QUEUED rows without a child reach this number, further queued requests
 *     get 503 {@code QUEUE_BACKPRESSURE}; 0 turns the quota off
 */
@ConfigurationProperties("ledger.admission")
public record AdmissionProperties(@DefaultValue("0") int maxPending) {

  public AdmissionProperties {
    if (maxPending < 0) {
      throw new IllegalArgumentException("ledger.admission.max-pending must be >= 0");
    }
  }
}
