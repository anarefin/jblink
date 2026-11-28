package com.jblink.ledger.web.dto.response;

import com.jblink.ledger.service.model.ChainReport;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * {@code GET /admin/verify-chain} (03 §13): the same report as the {@code verify-chain} command.
 *
 * @param verified whether every reported tenant's chain is intact
 */
public record ChainVerificationResponse(boolean verified, List<TenantChain> tenants) {

  /** One tenant's replay; the {@code broken_*} fields and {@code reason} are null when intact. */
  public record TenantChain(
      String tenantId,
      boolean verified,
      long lastSeq,
      String headHash,
      @Nullable Long brokenSeq,
      @Nullable String brokenTransactionId,
      @Nullable String reason) {}

  public static ChainVerificationResponse of(List<ChainReport> reports) {
    return new ChainVerificationResponse(
        reports.stream().allMatch(ChainReport::verified),
        reports.stream()
            .map(r ->
                new TenantChain(
                    r.tenantId(),
                    r.verified(),
                    r.lastSeq(),
                    r.headHash(),
                    r.brokenSeq(),
                    r.brokenTransactionId(),
                    r.reason()))
            .toList());
  }
}
