package com.jblink.ledger.service.impl;

import com.jblink.ledger.persistence.repository.BulkBatchRepository;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The items of a bulk batch, read in a read-only transaction of the bound tenant (03 §11). */
@Service
@Transactional(readOnly = true)
public class BatchItems {

  private final BulkBatchRepository batches;

  public BatchItems(BulkBatchRepository batches) {
    this.batches = batches;
  }

  public List<BulkBatchRepository.Item> of(String batchId) {
    return batches.items(batchId);
  }
}
