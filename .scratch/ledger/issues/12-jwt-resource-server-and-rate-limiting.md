# 12: JWT resource server and rate limiting

**What to build:** Human users and services can call the ledger with `Authorization: Bearer <JWT>` from a configured issuer instead of `X-Jblink-Key`: the tenant comes from a claim, scopes map onto the same `resource:action` matrix the API keys use, and `tenant_admin` / `platform_admin` roles grant master-key and platform rights. Every request is also subject to a distributed Bucket4j rate limit per tenant and credential, so one noisy client gets 429 `GEN_RATE_LIMITED` with `Retry-After` instead of degrading everyone. Defaults match Jblink (effectively unlimited) until an operator sets limits.

**Blocked by:** 04: API keys and scopes

**Status:** done

- [ ] WHEN `spring.security.oauth2.resourceserver.jwt.issuer-uri` or `jwk-set-uri` is configured AND a request carries a valid bearer JWT THE SYSTEM SHALL authenticate it and bind the tenant from the claim named by `ledger.security.jwt.tenant-claim` (default `ledger.tenant_id`) into the tenant context and the database session (07 §1, §2, §4.2).
- [ ] WHEN a JWT is malformed, expired, wrongly signed or from another issuer THE SYSTEM SHALL respond 401 `AUTH_INVALID_BEARER_TOKEN`; WHEN a valid JWT resolves no tenant THE SYSTEM SHALL respond 401 `AUTH_MISSING_PRINCIPAL`; WHEN the tenant is suspended THE SYSTEM SHALL respond 403 `TENANT_SUSPENDED` (07 §1, 06).
- [ ] WHEN a JWT carries `scope`/`scp` values of the form `ledger:<resource>:<action>`, or a configured claim listing Jblink-style `resource:action` scopes, THE SYSTEM SHALL turn them into authorities checked by the same central scope matrix as API keys, so the same request gets the same allow/deny for a JWT and for a key with equal scopes (07 §4.2, §5).
- [ ] WHEN a JWT carries role `tenant_admin` THE SYSTEM SHALL treat it as the tenant master key (all scopes in its tenant, `owner` required on key management); WHEN it carries role `platform_admin` THE SYSTEM SHALL allow the `/admin/tenants` API and nothing tenant-scoped without a tenant (07 §1, §4.2).
- [ ] WHEN a JWT-authenticated caller POSTs a body with `meta_data` THE SYSTEM SHALL inject `meta_data.JBLINK_GENERATED_BY = <sub>` (API-11).
- [ ] WHEN `ledger.rate-limit.rps` and/or `burst` are set THE SYSTEM SHALL enforce a Redisson-backed distributed bucket keyed `tenant:apiKey` (the JWT subject for bearer callers), falling back to the client IP for unauthenticated requests; if only `burst` is set rps = burst/2, if only `rps` is set burst = 2×rps; unset means Jblink's effectively unlimited 5M rps / 10M burst (07 §6, 09 §1.1).
- [ ] WHEN a caller exceeds its bucket THE SYSTEM SHALL respond 429 `GEN_RATE_LIMITED` in the standard error envelope with a `Retry-After` header, and buckets of one tenant or key SHALL NOT consume another's capacity (07 §3, §6).
- [ ] WHEN a tenant has rate limits in `tenants.settings` THE SYSTEM SHALL use them over the global `ledger.rate-limit.*` values; idle buckets expire after `ledger.rate-limit.bucket-expiry` (default 3h) (09 §1).
- [ ] Public paths (`/`, `/health`, `/actuator/health/**`) stay reachable without a JWT, and auth failures are written to the structured audit log with tenant and principal but never the token (07 §4.1, §11).
- [ ] Tests run against a locally served JWK set (no external IdP): JWT auth matrix (valid, expired, wrong issuer, missing tenant claim, scope denied, `tenant_admin`, `platform_admin`), rate-limit burst-then-429 across two app instances sharing Redis, and the ported Jblink `api/middleware/auth_test.go` cases `TestRateLimitMiddleware` and `TestInjectAPIKeyToMetadata` (JWT variant) (10 §4).
- [ ] Definition of done (10 §6) met: RLS isolation test for any new table, metrics/logs without PII, spec/OpenAPI updated if the API changed.
