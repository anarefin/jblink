package com.jblink.ledger.integration.reconciliation;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ValidationException;
import com.jblink.ledger.integration.net.AddressPolicy;
import com.jblink.ledger.integration.net.HostResolver;
import com.jblink.ledger.integration.net.OutboundUrlGuard;
import com.jblink.ledger.integration.net.OutboundUrlGuard.Target;
import java.net.URI;
import java.util.Collection;
import java.util.function.Supplier;

/**
 * The reconciliation face of the 07 §10 {@link OutboundUrlGuard}, a port of Jblink {@code
 * api/reconciliation_api.go} ({@code downloadAndUpload}, {@code hostAllowed}): hosts must be in
 * {@code ledger.reconciliation.upload-domain-whitelist} (empty denies everything). A malformed URL
 * is {@code RECON_UPLOAD_URL_INVALID}; anything else refused, on the first request or any redirect
 * hop, is {@code RECON_UPLOAD_HOST_NOT_ALLOWED}.
 */
public final class UploadUrlGuard {

  static final String HOST_NOT_ALLOWED = "upload host not allowed";

  private final OutboundUrlGuard guard;

  public UploadUrlGuard(Collection<String> whitelist, HostResolver resolver, AddressPolicy policy) {
    this.guard = OutboundUrlGuard.whitelist(whitelist, resolver, policy);
  }

  /**
   * The approved target of the URL the client gave.
   *
   * @throws ValidationException {@code RECON_UPLOAD_URL_INVALID} or {@code
   *     RECON_UPLOAD_HOST_NOT_ALLOWED}
   */
  public Target check(String rawUrl) {
    return mapped(() -> guard.check(rawUrl));
  }

  /** The approved redirect target; any failure is {@code RECON_UPLOAD_HOST_NOT_ALLOWED}. */
  public Target checkRedirect(URI from, String location) {
    return mapped(() -> guard.checkRedirect(from, location));
  }

  private static Target mapped(Supplier<Target> check) {
    try {
      return check.get();
    } catch (OutboundUrlGuard.RejectedException e) {
      if (e.reason() == OutboundUrlGuard.Reason.MALFORMED) {
        throw new ValidationException(
            ErrorCode.RECON_UPLOAD_URL_INVALID, "invalid upload URL: " + e.getMessage());
      }
      throw new ValidationException(ErrorCode.RECON_UPLOAD_HOST_NOT_ALLOWED, HOST_NOT_ALLOWED);
    }
  }
}
