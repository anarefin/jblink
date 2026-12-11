package com.jblink.ledger.service;

import com.jblink.ledger.service.model.MetadataChange;
import java.util.List;

/**
 * {@code GET /{ledgers|balances|transactions}/{id}/metadata/history} (jledger 06, Q4, D-106b):
 * every {@code meta_data} change of an entity of the bound tenant, oldest first.
 */
public interface MetadataHistoryService {

  /** The entity kinds that keep a metadata history. */
  enum Kind {
    LEDGER,
    BALANCE,
    TRANSACTION
  }

  int DEFAULT_LIMIT = 20;
  int MAX_LIMIT = 100;

  /**
   * One page of the changes, oldest first.
   *
   * @param limit 1 to {@link #MAX_LIMIT}
   * @param offset 0 or more
   * @throws com.jblink.ledger.common.exception.NotFoundException {@code LGR_NOT_FOUND}, {@code
   *     BAL_NOT_FOUND} or {@code TXN_NOT_FOUND} when the tenant has no such entity
   */
  List<MetadataChange> history(Kind kind, String id, int limit, long offset);
}
