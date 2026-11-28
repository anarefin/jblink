package com.jblink.ledger.service;

import com.jblink.ledger.service.model.OverdueScheduled;
import java.time.Instant;
import java.util.List;

/**
 * The sweeper's view of Postgres (04 §5): SCHEDULED parents of the bound tenant that are overdue
 * and still have no child, so their delayed task may have been lost with Redis.
 */
public interface OverdueScheduledTransactions {

  /**
   * Up to {@code limit} SCHEDULED parents due before {@code cutoff} with no child, earliest first.
   */
  List<OverdueScheduled> findOverdueScheduled(Instant cutoff, int limit);
}
