package com.jblink.ledger.integration.reconciliation;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.unit.DataSize;

/**
 * The URL-upload part of {@code ledger.reconciliation.*} (07 §10, 09 §1.1). Ticket 36 binds the run
 * settings of the same prefix separately.
 *
 * @param uploadDomainWhitelist hosts a URL upload may fetch from (exact, case-insensitive); empty
 *     denies every URL upload ({@code JBLINK_UPLOAD_DOMAIN_WHITELIST})
 * @param uploadUrlTimeout the whole fetch, body included ({@code JBLINK_UPLOAD_URL_TIMEOUT_SEC})
 * @param maxDownloadSize the largest body fetched; defaults to the multipart limit (API-8)
 */
@ConfigurationProperties("ledger.reconciliation")
public record ReconciliationUploadProperties(
    @DefaultValue List<String> uploadDomainWhitelist,
    @DefaultValue("30s") Duration uploadUrlTimeout,
    @DefaultValue("256MB") DataSize maxDownloadSize) {

  public ReconciliationUploadProperties {
    uploadDomainWhitelist = List.copyOf(uploadDomainWhitelist);
    if (!uploadUrlTimeout.isPositive() || maxDownloadSize.toBytes() <= 0) {
      throw new IllegalArgumentException(
          "ledger.reconciliation.upload-url-timeout and max-download-size must be positive");
    }
  }
}
