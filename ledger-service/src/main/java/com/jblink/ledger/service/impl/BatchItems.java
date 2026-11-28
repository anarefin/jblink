package com.jblink.ledger.service.impl;

import com.jblink.ledger.persistence.repository.BulkBatchRepository;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The items of a bulk batch, read in a read-only transaction of the bound tenant (03 §11). */
@Service
@Transactional(readOnly = true)
public class BatchItems {

  /**
   * One item of a batch.
   *
   * @param copyStatus the status of its {@code <ref>_q} copy, if a worker wrote one
   */
  public record Item(String transactionId, String status, @Nullable String copyStatus) {}

  private final BulkBatchRepository batches;

  public BatchItems(BulkBatchRepository batches) {
    this.batches = batches;
  }

  public List<Item> of(String batchId) {
    return batches.items(batchId).stream()
        .map(i -> new Item(i.transactionId(), i.status(), i.copyStatus()))
        .toList();
  }
}
