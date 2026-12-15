package com.jblink.ledger.web;

import org.springframework.test.web.servlet.request.RequestPostProcessor;

/**
 * Authenticated callers for slice tests (ADR 0005). Requests go through the real security chain:
 * each one carries the {@code X-Forwarded-Client-Cert} header the mTLS sidecar would set, sent from
 * 127.0.0.1 (a trusted proxy address by default). The SPIFFE IDs and their roles are configured in
 * {@code src/test/resources/application.yml}.
 */
public final class TestCallers {

  /** The SPIFFE ID of the sidecar that forwards the certificate (the {@code By=} element). */
  public static final String LEDGER = "spiffe://jblink.local/ledger";

  public static final String ADMIN = "spiffe://jblink.local/test-admin";
  public static final String POSTER = "spiffe://jblink.local/test-poster";
  public static final String READER = "spiffe://jblink.local/test-reader";
  public static final String OPS_RECON = "spiffe://jblink.local/test-recon";

  /** The admin caller ({@code admin} role: every scope). */
  public static RequestPostProcessor admin() {
    return caller(ADMIN);
  }

  /** A request from the trusted proxy whose client certificate carries {@code spiffeId}. */
  public static RequestPostProcessor caller(String spiffeId) {
    return request -> {
      request.setRemoteAddr("127.0.0.1");
      request.addHeader("X-Forwarded-Client-Cert", xfcc(spiffeId));
      return request;
    };
  }

  /** The XFCC value the sidecar sets for a client certificate with SAN URI {@code spiffeId}. */
  public static String xfcc(String spiffeId) {
    return "By=" + LEDGER + ";URI=" + spiffeId;
  }

  private TestCallers() {}
}
