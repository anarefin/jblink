package com.jblink.ledger.service;

import com.jblink.ledger.service.model.Export;
import java.time.LocalDate;
import java.util.List;

/**
 * CSV exports of the bound tenant's transactions and balance snapshots to MinIO/S3 (jledger 17,
 * spec Phase 5 item 2). An export runs in the background and streams, so its memory stays constant
 * whatever the range.
 */
public interface ExportService {

  /** What an export covers. */
  String TRANSACTIONS = "transactions";

  String BALANCE_SNAPSHOTS = "balance_snapshots";

  List<String> KINDS = List.of(TRANSACTIONS, BALANCE_SNAPSHOTS);

  /** Started by {@code POST /admin/exports}. */
  String TRIGGER_API = "API";

  /** Started by a passed EOD run ({@code ledger.export.after-eod}). */
  String TRIGGER_EOD = "EOD";

  /**
   * Starts an export of the bound tenant's {@code kinds} for the tenant-local business dates {@code
   * from..to} (both included) and returns it {@code pending}.
   *
   * @throws com.jblink.ledger.common.exception.ValidationException for an empty or unknown kind, a
   *     reversed range or one longer than {@code ledger.export.max-range-days}
   */
  Export start(LocalDate from, LocalDate to, List<String> kinds, String trigger);

  /**
   * Any tenant's export, for the platform admin.
   *
   * @throws com.jblink.ledger.common.exception.NotFoundException when there is none
   */
  Export get(String exportId);
}
