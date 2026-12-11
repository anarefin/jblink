package com.jblink.ledger.queue.scheduler;

import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.ExportService;
import com.jblink.ledger.service.TenantService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * The export recovery sweep (jledger 17, fix pass B): an export runs on a virtual thread of the
 * node that started it, so a node that dies mid-export leaves it {@code pending} or {@code running}
 * forever. Every {@code ledger.export.recovery-tick} each worker marks every tenant's exports
 * unfinished for longer than {@code ledger.export.stale-after} as {@code failed} ({@link
 * ExportService#failStale}); the client starts a new one. The update is idempotent, so no lock is
 * needed.
 */
public class ExportRecoveryJob {

  private static final Logger log = LoggerFactory.getLogger(ExportRecoveryJob.class);

  private final TenantService tenants;
  private final ExportService exports;

  public ExportRecoveryJob(TenantService tenants, ExportService exports) {
    this.tenants = tenants;
    this.exports = exports;
  }

  /** The schedule's entry point; never throws, so the schedule survives failures. */
  @Scheduled(
      fixedDelayString = "${ledger.export.recovery-tick:5m}",
      initialDelayString = "${ledger.export.recovery-tick:5m}")
  public void scheduled() {
    try {
      sweep();
    } catch (RuntimeException e) {
      log.warn("export recovery sweep failed: {}", e.toString());
    }
  }

  /** One sweep of every tenant; returns the exports marked failed. */
  public int sweep() {
    int[] failed = {0};
    tenants.forEachTenant(tenant -> {
      try {
        failed[0] += TenantContext.callAs(tenant.tenantId(), exports::failStale);
      } catch (RuntimeException e) {
        log.warn("export recovery of tenant {} failed: {}", tenant.tenantId(), e.toString());
      }
    });
    return failed[0];
  }
}
