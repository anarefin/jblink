package com.jblink.ledger.security.config;

import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code ledger.security.jwt.*} (07 §1, §4.2). Bearer JWTs are accepted only when Spring Boot's
 * {@code spring.security.oauth2.resourceserver.jwt.issuer-uri} or {@code jwk-set-uri} is set.
 *
 * <p>Claim names are looked up literally first, then as a dotted path into nested objects, so
 * {@code ledger.tenant_id} matches both {@code {"ledger.tenant_id": ...}} and {@code {"ledger":
 * {"tenant_id": ...}}}.
 *
 * @param tenantClaim the claim holding the tenant id
 * @param rolesClaim the claim listing roles ({@code tenant_admin}, {@code platform_admin}), for
 *     example {@code realm_access.roles} for Keycloak
 * @param scopesClaim an optional claim listing Jblink-style {@code resource:action} scopes, read in
 *     addition to {@code ledger:<resource>:<action>} values of {@code scope} / {@code scp}
 */
@ConfigurationProperties("ledger.security.jwt")
public record JwtProperties(
    @DefaultValue("ledger.tenant_id") String tenantClaim,
    @DefaultValue("roles") String rolesClaim,
    @Nullable String scopesClaim) {}
