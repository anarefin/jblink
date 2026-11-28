package com.jblink.ledger.service;

import com.jblink.ledger.service.model.BulkInflightItem;
import com.jblink.ledger.service.model.BulkInflightOutcome;
import com.jblink.ledger.service.model.InflightAction;
import java.util.List;

/**
 * {@code POST /transactions/inflight/bulk/{commit|void}} (03 §7 IF-12, BK-7), a port of Jblink
 * {@code BulkInflightUpdate} and {@code queueBulkInflight}: each item is one {@link
 * InflightService#act} of its own (its own action lock, balance locks and database transaction),
 * run on a bounded pool; one item's failure is reported in its result and never stops the others.
 */
public interface BulkInflightService {

  /** BK-7: the items one request may carry. */
  int MAX_ITEMS = 100;

  /**
   * Commits or voids every item for the bound tenant, now ({@code skipQueue}, IF-9) or as queued
   * actions (IF-7). Results come back in request order.
   *
   * @throws com.jblink.ledger.common.exception.ValidationException {@code TXN_BULK_EMPTY} or {@code
   *     TXN_BULK_LIMIT_EXCEEDED}; nothing is acted on
   */
  BulkInflightOutcome act(InflightAction action, List<BulkInflightItem> items, boolean skipQueue);
}
