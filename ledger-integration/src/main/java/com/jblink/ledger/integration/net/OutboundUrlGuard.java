package com.jblink.ledger.integration.net;

import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/**
 * The 07 §10 SSRF guard for any server-side request to a client-supplied URL: reconciliation
 * uploads (host whitelist) and tenant webhook and hook URLs ({@link #anyHost}). A URL passes when:
 *
 * <ul>
 *   <li>it is an absolute {@code http}/{@code https} URL with a host and no user info;
 *   <li>its host passes the host filter (for uploads, an exact case-insensitive whitelist where an
 *       empty list denies everything);
 *   <li>every address the host resolves to passes the {@link AddressPolicy}.
 * </ul>
 *
 * The result is a {@link Target} carrying the approved addresses; {@link PinnedHttpClient} connects
 * only to those, so the host is never resolved a second time (no DNS-rebinding window). Redirects
 * are not followed by anyone but the caller, which runs each hop through {@link #checkRedirect}.
 */
public final class OutboundUrlGuard {

  /** Why a URL was refused; callers map it to their own error code. */
  public enum Reason {
    /** Not an absolute http(s) URL with a host and no user info. */
    MALFORMED,
    /** The host, or an address it resolves to, is not allowed. */
    NOT_ALLOWED,
    /** The host resolves to no address (now); nothing can be reached through it. */
    UNRESOLVED
  }

  /** A refused URL. The message never echoes the URL. */
  public static final class RejectedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final Reason reason;

    RejectedException(Reason reason, String message) {
      super(message);
      this.reason = reason;
    }

    public Reason reason() {
      return reason;
    }
  }

  /**
   * An approved request target.
   *
   * @param host the lower-case host as written in the URL (no IPv6 brackets), for the Host header,
   *     SNI and certificate checks
   * @param port the explicit port, or 80/443 by scheme
   * @param addresses every address {@code host} resolved to, all approved; connect only to these
   */
  public record Target(URI uri, String host, int port, List<InetAddress> addresses) {

    public Target {
      addresses = List.copyOf(addresses);
    }

    public boolean isHttps() {
      return "https".equalsIgnoreCase(uri.getScheme());
    }
  }

  private final Predicate<String> hostAllowed;
  private final HostResolver resolver;
  private final AddressPolicy policy;

  public OutboundUrlGuard(
      Predicate<String> hostAllowed, HostResolver resolver, AddressPolicy policy) {
    this.hostAllowed = hostAllowed;
    this.resolver = resolver;
    this.policy = policy;
  }

  /** A guard that allows only the listed hosts (exact, case-insensitive); empty denies all. */
  public static OutboundUrlGuard whitelist(
      Collection<String> hosts, HostResolver resolver, AddressPolicy policy) {
    Set<String> allowed =
        hosts.stream()
            .map(h -> h.strip().toLowerCase(Locale.ROOT))
            .filter(h -> !h.isEmpty())
            .collect(Collectors.toUnmodifiableSet());
    return new OutboundUrlGuard(allowed::contains, resolver, policy);
  }

  /** A guard for tenant-set URLs (webhooks, hooks): any host, as long as its addresses pass. */
  public static OutboundUrlGuard anyHost(HostResolver resolver, AddressPolicy policy) {
    return new OutboundUrlGuard(host -> true, resolver, policy);
  }

  /**
   * The target of {@code rawUrl}, once it passes every check.
   *
   * @throws RejectedException {@link Reason#MALFORMED}, {@link Reason#NOT_ALLOWED} or {@link
   *     Reason#UNRESOLVED}
   */
  public Target check(String rawUrl) {
    URI uri;
    try {
      uri = new URI(rawUrl.strip());
    } catch (URISyntaxException e) {
      throw new RejectedException(Reason.MALFORMED, "invalid URL");
    }
    if (!uri.isAbsolute()) {
      throw new RejectedException(Reason.MALFORMED, "invalid URL");
    }
    if (!isHttp(uri)) {
      throw new RejectedException(Reason.MALFORMED, "URL must use http or https");
    }
    if (!hasHost(uri)) {
      throw new RejectedException(Reason.MALFORMED, "invalid URL");
    }
    return approve(uri);
  }

  /**
   * The redirect target {@code location} (absolute or relative to {@code from}), once it passes the
   * same checks; any failure is {@link Reason#NOT_ALLOWED}.
   */
  public Target checkRedirect(URI from, String location) {
    URI next;
    try {
      next = from.resolve(new URI(location.strip()));
    } catch (URISyntaxException | IllegalArgumentException e) {
      throw notAllowed();
    }
    if (!isHttp(next) || !hasHost(next)) {
      throw notAllowed();
    }
    return approve(next);
  }

  private Target approve(URI uri) {
    String host = hostOf(uri);
    if (!hostAllowed.test(host)) {
      throw notAllowed();
    }
    InetAddress[] addresses;
    try {
      addresses = resolver.resolve(host);
    } catch (UnknownHostException e) {
      throw unresolved();
    }
    if (addresses.length == 0) {
      throw unresolved();
    }
    for (InetAddress address : addresses) {
      if (!policy.allows(address)) {
        throw notAllowed();
      }
    }
    int port = uri.getPort() != -1 ? uri.getPort() : isHttps(uri) ? 443 : 80;
    return new Target(uri, host, port, List.of(addresses));
  }

  /** {@code scheme://host[:port]} of {@code uri}: never its user info, path, query or fragment. */
  public static String origin(URI uri) {
    StringBuilder b = new StringBuilder();
    b.append(uri.getScheme()).append("://").append(uri.getRawAuthority() == null ? "" : host(uri));
    if (uri.getPort() != -1) {
      b.append(':').append(uri.getPort());
    }
    return b.toString();
  }

  private static String host(URI uri) {
    @Nullable String host = uri.getHost();
    return host == null ? "" : host;
  }

  private static boolean hasHost(URI uri) {
    @Nullable String host = uri.getHost();
    return host != null && !host.isEmpty() && uri.getRawUserInfo() == null;
  }

  private static String hostOf(URI uri) {
    String host = String.valueOf(uri.getHost()).toLowerCase(Locale.ROOT);
    if (host.startsWith("[") && host.endsWith("]")) {
      host = host.substring(1, host.length() - 1);
    }
    return host;
  }

  private static boolean isHttp(URI uri) {
    @Nullable String scheme = uri.getScheme();
    return scheme != null && (scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"));
  }

  private static boolean isHttps(URI uri) {
    return "https".equalsIgnoreCase(uri.getScheme());
  }

  private static RejectedException unresolved() {
    return new RejectedException(Reason.UNRESOLVED, "host does not resolve");
  }

  private static RejectedException notAllowed() {
    return new RejectedException(Reason.NOT_ALLOWED, "host not allowed");
  }
}
