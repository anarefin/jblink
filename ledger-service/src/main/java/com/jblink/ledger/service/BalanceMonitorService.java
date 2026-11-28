package com.jblink.ledger.service;

import com.jblink.ledger.service.domain.BalanceSnapshot;
import com.jblink.ledger.service.model.BalanceMonitor;
import com.jblink.ledger.service.model.BalanceMonitorPatch;
import com.jblink.ledger.service.model.NewBalanceMonitor;
import java.util.List;

/**
 * Balance monitors of the bound tenant (05 §4, 08 §3; ticket 28), a port of Jblink {@code
 * balance.go:79-172, 396-577}.
 */
public interface BalanceMonitorService {

  /**
   * Stores a monitor with a new {@code mon_} id and {@code precise_value = round(value ×
   * precision)}; the trigger defaults to {@code edge}.
   *
   * @throws com.jblink.ledger.common.exception.NotFoundException {@code BAL_NOT_FOUND} when the
   *     balance is not the tenant's
   * @throws com.jblink.ledger.common.exception.ValidationException {@code GEN_VALIDATION_ERROR} for
   *     an unknown field, operator or trigger
   */
  BalanceMonitor create(NewBalanceMonitor monitor);

  /**
   * One monitor.
   *
   * @throws com.jblink.ledger.common.exception.NotFoundException {@code BAL_MONITOR_NOT_FOUND}
   */
  BalanceMonitor get(String monitorId);

  /** Every monitor of the tenant, oldest first. */
  List<BalanceMonitor> list();

  /** The monitors of one balance, oldest first (none for an unknown balance). */
  List<BalanceMonitor> listByBalance(String balanceId);

  /**
   * Applies {@code patch}; the edge state is re-armed only when what the monitor watches changes.
   *
   * @return {@code true} when a sent precision was left unchanged because no value came with it
   *     (Jblink {@code precision_unchanged})
   * @throws com.jblink.ledger.common.exception.NotFoundException {@code BAL_MONITOR_NOT_FOUND}, or
   *     {@code BAL_NOT_FOUND} for a new balance id the tenant does not have
   * @throws com.jblink.ledger.common.exception.ValidationException {@code GEN_VALIDATION_ERROR}
   */
  boolean update(String monitorId, BalanceMonitorPatch patch);

  /**
   * Deletes a monitor.
   *
   * @throws com.jblink.ledger.common.exception.NotFoundException {@code BAL_MONITOR_NOT_FOUND}
   */
  void delete(String monitorId);

  /**
   * Evaluates the monitors of {@code balance} against that committed write (08 §3), in one database
   * transaction: a {@code level} monitor whose condition holds writes a {@code balance.monitor}
   * webhook row; an {@code edge} monitor records its state with a compare-and-swap on the balance
   * version and writes the row only when the CAS moved it from false to true.
   *
   * @return the number of monitors that fired
   */
  int evaluate(BalanceSnapshot balance);
}
