package com.jblink.ledger;

import static io.restassured.RestAssured.given;

import io.restassured.http.ContentType;
import io.restassured.specification.RequestSpecification;

/**
 * Authenticated callers for the HTTP integration tests (ADR 0005). The ledger never sees the TLS
 * handshake: the mTLS proxy in front of it forwards the verified client certificate in {@code
 * X-Forwarded-Client-Cert}. A test request sends that header itself from 127.0.0.1, which is a
 * trusted proxy address by default. The SPIFFE IDs and their roles are configured in {@code
 * src/test/resources/config/application.yml}.
 */
public final class TestCallers {

  public static final String HEADER = "X-Forwarded-Client-Cert";

  /** The SPIFFE ID of the sidecar that forwards the certificate (the {@code By=} element). */
  public static final String LEDGER = "spiffe://jblink.local/ledger";

  /** Every role: the default caller of tests that are not about authorisation. */
  public static final String ALL = "spiffe://jblink.local/test-all";

  public static final String ADMIN = "spiffe://jblink.local/test-admin";
  public static final String POSTER = "spiffe://jblink.local/test-poster";
  public static final String READER = "spiffe://jblink.local/test-reader";
  public static final String OPS_RECON = "spiffe://jblink.local/test-recon";

  /** A well-formed SPIFFE ID that is not a configured caller (403). */
  public static final String UNKNOWN = "spiffe://jblink.local/test-unknown";

  /** The XFCC value the sidecar sets for a client certificate with SAN URI {@code spiffeId}. */
  public static String xfcc(String spiffeId) {
    return "By=" + LEDGER + ";URI=" + spiffeId;
  }

  /** A JSON request to the app on {@code port} as the caller with every role. */
  public static RequestSpecification as(int port) {
    return as(port, ALL);
  }

  /** A JSON request to the app on {@code port} as the caller {@code spiffeId}. */
  public static RequestSpecification as(int port, String spiffeId) {
    return given().port(port).header(HEADER, xfcc(spiffeId)).contentType(ContentType.JSON);
  }

  private TestCallers() {}
}
