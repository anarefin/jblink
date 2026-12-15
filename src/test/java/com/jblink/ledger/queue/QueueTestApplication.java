package com.jblink.ledger.queue;

import com.jblink.ledger.testsupport.SliceTestApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;

/**
 * Boot anchor for the queue integration tests: scans common, persistence, service and queue (no
 * security, integration or web beans). See {@link SliceTestApplication}.
 */
@SliceTestApplication
@SpringBootApplication(
    scanBasePackages = {
      "com.jblink.ledger.common",
      "com.jblink.ledger.persistence",
      "com.jblink.ledger.service",
      "com.jblink.ledger.queue"
    })
@EntityScan("com.jblink.ledger.persistence")
@EnableJpaRepositories("com.jblink.ledger.persistence")
public class QueueTestApplication {}
