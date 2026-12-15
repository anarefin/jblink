package com.jblink.ledger.service;

import com.jblink.ledger.service.model.CdcSlot;
import java.util.Optional;

/**
 * The CDC replication slot Debezium streams {@code ledger_events} from (jledger 13, 18). Feeds the
 * {@code ledger.cdc.slot.*} gauges.
 */
public interface CdcSlotService {

  /** The slot's state; empty when it does not exist (no {@code cdc} profile) or cannot be read. */
  Optional<CdcSlot> slot();
}
