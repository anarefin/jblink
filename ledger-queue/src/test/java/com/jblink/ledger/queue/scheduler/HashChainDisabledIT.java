package com.jblink.ledger.queue.scheduler;

import static org.assertj.core.api.Assertions.assertThat;

import com.jblink.ledger.QueueTestApplication;
import com.jblink.ledger.service.metrics.ChainMetrics;
import com.jblink.ledger.testsupport.LedgerContainersConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;

/**
 * 03 §13: while {@code ledger.transaction.hashchain.enabled=false} (the default) no sealer runs.
 */
@SpringBootTest(
    classes = QueueTestApplication.class,
    properties = {
      "spring.flyway.enabled=false",
      "ledger.tenancy.master-key-bcrypt-cost=4",
      "ledger.queue.number-of-queues=1",
      "ledger.queue.worker.enabled=true"
    })
@Import(LedgerContainersConfiguration.class)
class HashChainDisabledIT {

  @Autowired ApplicationContext context;

  @Test
  void noSealingJobRunsByDefault() {
    assertThat(context.getBeanNamesForType(HashChainJob.class)).isEmpty();
    assertThat(context.getBeanNamesForType(ChainMetrics.class)).isEmpty();
  }
}
