package com.jblink.ledger.security.config;

import java.util.List;
import java.util.Optional;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.Environment;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.SupplierJwtDecoder;

/**
 * The bearer-token decoder (07 §4.2), built from Spring Boot's {@code
 * spring.security.oauth2.resourceserver.jwt.*} names. JWT is on when {@code issuer-uri} or {@code
 * jwk-set-uri} is set, and then start-up requires both:
 *
 * <ul>
 *   <li>{@code issuer-uri}: every token's {@code iss} must equal it;
 *   <li>{@code audiences}: every token's {@code aud} must contain one of them.
 * </ul>
 *
 * Tokens must also carry {@code exp} (and pass the default timestamp checks), so a JWT caller has a
 * bounded lifetime that ticket 04's expiry cap applies to. Keys come from {@code jwk-set-uri} when
 * set, else from the issuer's discovery document, fetched on first use.
 */
public final class LedgerJwtDecoders {

  static final String PREFIX = "spring.security.oauth2.resourceserver.jwt.";

  private LedgerJwtDecoders() {}

  /**
   * The decoder, or empty when JWT is not configured.
   *
   * @throws IllegalStateException when JWT is configured without an issuer or an audience
   */
  public static Optional<JwtDecoder> create(Environment environment) {
    String issuer = text(environment, "issuer-uri");
    String jwkSetUri = text(environment, "jwk-set-uri");
    if (issuer == null && jwkSetUri == null) {
      return Optional.empty();
    }
    if (issuer == null) {
      throw new IllegalStateException(
          "JWT authentication needs " + PREFIX + "issuer-uri: tokens' iss is always validated");
    }
    List<String> audiences =
        Binder.get(environment)
            .bind(PREFIX + "audiences", Bindable.listOf(String.class))
            .orElse(List.of())
            .stream()
            .map(String::trim)
            .filter(a -> !a.isEmpty())
            .toList();
    if (audiences.isEmpty()) {
      throw new IllegalStateException(
          "JWT authentication needs " + PREFIX + "audiences: tokens' aud is always validated");
    }
    OAuth2TokenValidator<Jwt> validator = validator(issuer, audiences);
    if (jwkSetUri != null) {
      NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(jwkSetUri).build();
      decoder.setJwtValidator(validator);
      return Optional.of(decoder);
    }
    String location = issuer;
    return Optional.of(
        new SupplierJwtDecoder(() -> {
          NimbusJwtDecoder decoder = NimbusJwtDecoder.withIssuerLocation(location).build();
          decoder.setJwtValidator(validator);
          return decoder;
        }));
  }

  static OAuth2TokenValidator<Jwt> validator(String issuer, List<String> audiences) {
    return new DelegatingOAuth2TokenValidator<>(
        JwtValidators.createDefaultWithIssuer(issuer),
        new JwtClaimValidator<Object>(JwtClaimNames.EXP, exp -> exp != null),
        new JwtClaimValidator<Object>(
            JwtClaimNames.AUD,
            aud -> aud instanceof List<?> list && list.stream().anyMatch(audiences::contains)));
  }

  private static @org.jspecify.annotations.Nullable String text(Environment env, String name) {
    String value = env.getProperty(PREFIX + name);
    return value == null || value.isBlank() ? null : value.trim();
  }
}
