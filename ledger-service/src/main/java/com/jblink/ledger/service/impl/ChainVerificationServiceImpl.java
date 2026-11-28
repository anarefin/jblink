package com.jblink.ledger.service.impl;

import com.jblink.ledger.common.tenant.TenantContext;
import com.jblink.ledger.service.ChainVerificationService;
import com.jblink.ledger.service.HashChainService;
import com.jblink.ledger.service.TenantService;
import com.jblink.ledger.service.model.ChainReport;
import com.jblink.ledger.service.model.Tenant;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;

/**
 * {@code verify-chain} across tenants (03 §13, 09 §5): each tenant's chain is replayed under that
 * tenant's binding, so RLS still scopes every read. Logs carry only ids and sequences.
 */
@Service
public class ChainVerificationServiceImpl implements ChainVerificationService {

  private static final int TENANT_PAGE = 100;

  private final TenantService tenants;
  private final HashChainService chain;

  public ChainVerificationServiceImpl(TenantService tenants, HashChainService chain) {
    this.tenants = tenants;
    this.chain = chain;
  }

  @Override
  public List<ChainReport> verify(@Nullable String tenantId) {
    if (tenantId != null) {
      String id = tenants.get(tenantId).tenantId();
      return List.of(TenantContext.callAs(id, chain::verify));
    }
    List<ChainReport> reports = new ArrayList<>();
    for (int offset = 0; ; offset += TENANT_PAGE) {
      List<Tenant> page = tenants.list(TENANT_PAGE, offset);
      for (Tenant tenant : page) {
        reports.add(TenantContext.callAs(tenant.tenantId(), chain::verify));
      }
      if (page.size() < TENANT_PAGE) {
        return reports;
      }
    }
  }
}
