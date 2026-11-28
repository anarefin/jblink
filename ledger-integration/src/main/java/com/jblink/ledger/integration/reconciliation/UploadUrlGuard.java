package com.jblink.ledger.integration.reconciliation;

import com.jblink.ledger.common.exception.ErrorCode;
import com.jblink.ledger.common.exception.ValidationException;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.util.Collection;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/**
 * The 07 §10 SSRF guard for reconciliation URL uploads, a port of Blnk {@code
 * api/reconciliation_api.go} ({@code downloadAndUpload}, {@code hostAllowed}) hardened as the spec
 * asks:
 *
 * <ul>
 *   <li>only absolute {@code http}/{@code https} URLs with a host and no user info;
 *   <li>the host must be in {@code ledger.reconciliation.upload-domain-whitelist} (exact,
 *       case-insensitive; an empty list denies everything);
 *   <li>every address the host resolves to must pass the {@link AddressPolicy} (public unicast
 *       only), so a whitelisted name pointing inside the network is refused too;
 *   <li>the same checks apply to every redirect hop.
 * </ul>
 *
 * A malformed URL is {@code RECON_UPLOAD_URL_INVALID}; anything else refused is {@code
 * RECON_UPLOAD_HOST_NOT_ALLOWED}.
 */
public final class UploadUrlGuard {

  static final String HOST_NOT_ALLOWED = "upload host not allowed";

  private final Set<String> whitelist;
  private final HostResolver resolver;
  private final AddressPolicy policy;

  public UploadUrlGuard(Collection<String> whitelist, HostResolver resolver, AddressPolicy policy) {
    this.whitelist =
        whitelist.stream()
            .map(h -> h.strip().toLowerCase(Locale.ROOT))
            .filter(h -> !h.isEmpty())
            .collect(Collectors.toUnmodifiableSet());
    this.resolver = resolver;
    this.policy = policy;
  }

  /**
   * The URL the client gave, once it passes every check.
   *
   * @throws ValidationException {@code RECON_UPLOAD_URL_INVALID} or {@code
   *     RECON_UPLOAD_HOST_NOT_ALLOWED}
   */
  public URI check(String rawUrl) {
    URI uri = parse(rawUrl);
    if (uri == null) {
      throw new ValidationException(ErrorCode.RECON_UPLOAD_URL_INVALID, "invalid upload URL");
    }
    if (!isHttp(uri)) {
      throw new ValidationException(
          ErrorCode.RECON_UPLOAD_URL_INVALID, "upload URL must use http or https");
    }
    String host = uri.getHost();
    if (host == null || host.isEmpty() || uri.getRawUserInfo() != null) {
      throw new ValidationException(ErrorCode.RECON_UPLOAD_URL_INVALID, "invalid upload URL");
    }
    return allowed(uri);
  }

  /**
   * The redirect target {@code location} (absolute or relative to {@code from}), once it passes the
   * same checks; any failure is {@code RECON_UPLOAD_HOST_NOT_ALLOWED}.
   */
  public URI checkRedirect(URI from, String location) {
    URI next;
    try {
      next = from.resolve(new URI(location.strip()));
    } catch (URISyntaxException | IllegalArgumentException e) {
      throw notAllowed();
    }
    String host = next.getHost();
    if (!isHttp(next) || host == null || host.isEmpty() || next.getRawUserInfo() != null) {
      throw notAllowed();
    }
    return allowed(next);
  }

  private URI allowed(URI uri) {
    String host = hostOf(uri);
    if (!whitelist.contains(host)) {
      throw notAllowed();
    }
    InetAddress[] addresses;
    try {
      addresses = resolver.resolve(host);
    } catch (UnknownHostException e) {
      throw notAllowed();
    }
    if (addresses.length == 0) {
      throw notAllowed();
    }
    for (InetAddress address : addresses) {
      if (!policy.allows(address)) {
        throw notAllowed();
      }
    }
    return uri;
  }

  private static String hostOf(URI uri) {
    String host = String.valueOf(uri.getHost()).toLowerCase(Locale.ROOT);
    if (host.startsWith("[") && host.endsWith("]")) {
      host = host.substring(1, host.length() - 1);
    }
    return host;
  }

  private static boolean isHttp(URI uri) {
    String scheme = uri.getScheme();
    return scheme != null && (scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"));
  }

  private static @Nullable URI parse(String raw) {
    try {
      URI uri = new URI(raw.strip());
      return uri.isAbsolute() ? uri : null;
    } catch (URISyntaxException e) {
      return null;
    }
  }

  private static ValidationException notAllowed() {
    return new ValidationException(ErrorCode.RECON_UPLOAD_HOST_NOT_ALLOWED, HOST_NOT_ALLOWED);
  }
}
