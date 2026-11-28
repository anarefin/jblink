package com.jblink.ledger.service;

import com.jblink.ledger.service.model.FilteredPage;
import com.jblink.ledger.service.model.InstantExternalRecord;
import com.jblink.ledger.service.model.Reconciliation;
import com.jblink.ledger.service.model.StartReconciliation;
import java.util.List;

/**
 * Reconciliation runs of the bound tenant (05 §11, 08 §5.4), a port of Jblink {@code
 * reconciliation.go} {@code StartReconciliation}, {@code StartInstantReconciliation} and {@code
 * GetReconciliation}. Starting only records the run ({@code started}); a worker processes it
 * through {@link ReconciliationRunService}.
 */
public interface ReconciliationService {

  /**
   * Records a run of {@code uploadId} with a snapshot of the named rules.
   *
   * @return the new {@code recon_<uuidv7>}
   * @throws com.jblink.ledger.common.exception.ValidationException {@code
   *     RECON_MATCHING_RULES_REQUIRED} with no rule ids, {@code GEN_VALIDATION_ERROR} for an
   *     unsupported strategy or a missing or unsupported grouping criteria
   * @throws com.jblink.ledger.common.exception.NotFoundException {@code RECON_RULE_NOT_FOUND}
   */
  String start(String uploadId, StartReconciliation request);

  /**
   * Stores {@code externals} under a new {@code upload_<uuidv7>} and records a run of it, in one
   * transaction. A {@code null} strategy is {@code ledger.reconciliation.default-strategy}.
   *
   * @return the new {@code recon_<uuidv7>}
   * @throws com.jblink.ledger.common.exception.ValidationException {@code
   *     RECON_EXTERNAL_TXNS_REQUIRED} for an empty list, {@code GEN_VALIDATION_ERROR} for more than
   *     the limit or an id repeated in the list, and as {@link #start}
   */
  String startInstant(List<InstantExternalRecord> externals, StartReconciliation request);

  /**
   * One run.
   *
   * @throws com.jblink.ledger.common.exception.NotFoundException {@code RECON_NOT_FOUND}
   */
  Reconciliation get(String reconciliationId);

  /**
   * A page of the bound tenant's runs, oldest first, for the search reindex (08 §4, item 18);
   * {@code withCount} also returns the total.
   */
  FilteredPage<Reconciliation> list(int limit, int offset, boolean withCount);
}
