package com.jblink.ledger.testsupport;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * A local identity provider for JWT tests (10 §4): an RSA key whose public JWK set is served over
 * HTTP on a loopback port, and a token builder signing with it. No external IdP is involved.
 *
 * <p>Point the app at it with {@code spring.security.oauth2.resourceserver.jwt.jwk-set-uri =
 * }{@link #jwkSetUri()} and {@code issuer-uri = }{@link #issuer()}.
 */
public final class LocalJwtIssuer implements AutoCloseable {

  /** The audience every token carries unless told otherwise. */
  public static final String AUDIENCE = "ledger-api";

  private static @Nullable LocalJwtIssuer shared;

  private final RSAKey key;
  private final RSAKey stranger;
  private final HttpServer server;
  private final String base;

  private LocalJwtIssuer() {
    key = generate();
    stranger = generate();
    try {
      server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    byte[] jwks = new JWKSet(key.toPublicJWK()).toString(true).getBytes(StandardCharsets.UTF_8);
    server.createContext(
        "/jwks",
        exchange -> {
          exchange.getResponseHeaders().add("Content-Type", "application/json");
          exchange.sendResponseHeaders(200, jwks.length);
          try (OutputStream out = exchange.getResponseBody()) {
            out.write(jwks);
          }
        });
    server.start();
    base = "http://127.0.0.1:" + server.getAddress().getPort();
  }

  /** One issuer per JVM, started on first use. */
  public static synchronized LocalJwtIssuer shared() {
    LocalJwtIssuer issuer = shared;
    if (issuer == null) {
      issuer = new LocalJwtIssuer();
      shared = issuer;
    }
    return issuer;
  }

  public String issuer() {
    return base + "/issuer";
  }

  public String jwkSetUri() {
    return base + "/jwks";
  }

  /** A token builder for {@code subject}, issued by this issuer and valid for five minutes. */
  public Token token(String subject) {
    return new Token(subject);
  }

  @Override
  public void close() {
    server.stop(0);
  }

  private static RSAKey generate() {
    try {
      return new RSAKeyGenerator(2048)
          .keyUse(KeyUse.SIGNATURE)
          .keyID(UUID.randomUUID().toString())
          .generate();
    } catch (JOSEException e) {
      throw new IllegalStateException(e);
    }
  }

  /** A JWT under construction. */
  public final class Token {

    private final Map<String, Object> claims = new LinkedHashMap<>();
    private String tokenIssuer = LocalJwtIssuer.this.issuer();
    private @Nullable Instant expiresAt = Instant.now().plus(Duration.ofMinutes(5));
    private boolean wrongKey;

    private Token(String subject) {
      claims.put("sub", subject);
      claims.put("aud", AUDIENCE);
    }

    /** Replaces the default {@value LocalJwtIssuer#AUDIENCE} audience. */
    public Token audience(String value) {
      claims.put("aud", value);
      return this;
    }

    public Token withoutAudience() {
      claims.remove("aud");
      return this;
    }

    public Token withoutExpiry() {
      expiresAt = null;
      return this;
    }

    /** Any claim: the tenant claim, {@code scope}, {@code roles}... */
    public Token claim(String name, Object value) {
      claims.put(name, value);
      return this;
    }

    public Token issuer(String value) {
      tokenIssuer = value;
      return this;
    }

    public Token expiresAt(Instant value) {
      expiresAt = value;
      return this;
    }

    /** Signs with a key the JWK set does not contain. */
    public Token signedByAStranger() {
      wrongKey = true;
      return this;
    }

    /** The compact serialization. */
    public String sign() {
      JWTClaimsSet.Builder set =
          new JWTClaimsSet.Builder()
              .issuer(tokenIssuer)
              .issueTime(Date.from(Instant.now().minusSeconds(120)));
      if (expiresAt != null) {
        set.expirationTime(Date.from(expiresAt));
      }
      claims.forEach(set::claim);
      RSAKey signing = wrongKey ? stranger : key;
      SignedJWT jwt =
          new SignedJWT(
              new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(signing.getKeyID()).build(),
              set.build());
      try {
        jwt.sign(new RSASSASigner(signing));
      } catch (JOSEException e) {
        throw new IllegalStateException(e);
      }
      return jwt.serialize();
    }
  }
}
