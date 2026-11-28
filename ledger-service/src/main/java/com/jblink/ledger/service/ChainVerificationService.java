package com.jblink.ledger.service;

import com.jblink.ledger.service.model.ChainReport;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * {@code verify-chain} (03 §13, 09 §5) for the platform admin: the CLI command and the admin
 * endpoint. Binds each tenant in turn; the caller needs no tenant bound.
 */
public interface ChainVerificationService {

  /**
   * Verifies one tenant's chain, or every tenant's when {@code tenantId} is {@code null}.
   *
   * @throws com.jblink.ledger.common.exception.NotFoundException {@code TENANT_NOT_FOUND} for an
   *     unknown tenant
   */
  List<ChainReport> verify(@Nullable String tenantId);
}
