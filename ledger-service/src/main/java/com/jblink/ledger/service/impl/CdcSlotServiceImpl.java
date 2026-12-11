package com.jblink.ledger.service.impl;

import com.jblink.ledger.persistence.repository.CdcSlotRepository;
import com.jblink.ledger.service.CdcSlotService;
import com.jblink.ledger.service.model.CdcSlot;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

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

  /** Runs in its own read-only transaction, which binds {@code app.tenant_id} (07 §2). */
  @Override
  @Transactional(readOnly = true)
  public Optional<CdcSlot> slot() {
    return repository.find(slotName).map(s -> new CdcSlot(s.active(), s.lagBytes()));
  }
}
