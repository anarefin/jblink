package com.jblink.ledger.service.impl;

import com.jblink.ledger.persistence.repository.CdcSlotRepository;
import com.jblink.ledger.service.CdcSlotService;
import com.jblink.ledger.service.model.CdcSlot;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * {@link CdcSlotService} over {@code pg_replication_slots}. The slot is {@code
 * ledger.cdc.slot-name}, by default Debezium's {@code jblink_cdc_events} (D-113.1).
 */
@Service
public class CdcSlotServiceImpl implements CdcSlotService {

  private final CdcSlotRepository repository;
  private final String slotName;

  CdcSlotServiceImpl(
      CdcSlotRepository repository,
      @Value("${ledger.cdc.slot-name:jblink_cdc_events}") String slotName) {
    this.repository = repository;
    this.slotName = slotName;
  }

  @Override
  public Optional<CdcSlot> slot() {
    return repository.find(slotName).map(s -> new CdcSlot(s.active(), s.lagBytes()));
  }
}
