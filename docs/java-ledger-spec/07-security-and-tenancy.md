# 07: Security and Multi-Tenancy

## 1. Tenancy model (A-5, D-8)
- A **tenant** is an isolated customer. Every business row carries `tenant_id`, and PostgreSQL RLS enforces isolation (02 §3).
- **Tenant resolution, in order:**
  1. JWT claim `ledger.tenant_id`, which can be configured as `ledger.security.jwt.tenant-claim`.
  2. The API key record's `tenant_id`.
  3. The tenant master key: `X-Jblink-Key` may carry `<tenant_id>.<secret>`, or a separate `X-Tenant-Id` header together with a master secret. **Decided (A-14): `mk_<tenant_id>_<secret>`**, routed without a lookup and verified against `tenants.master_key_hash`.
- There is no default tenant. Requests that resolve no tenant → 401 `AUTH_MISSING_PRINCIPAL`.
- A suspended tenant → 403 `TENANT_SUSPENDED`.
- **Tenant timezone (jledger 09, D-109.1):** `tenants.timezone` is an IANA zone ID (default `Asia/Dhaka`). `POST` and `PATCH /admin/tenants` accept `timezone`, every tenant response returns it, and a non-IANA value is 400 `TENANT_INVALID_TIMEZONE`. Daily jobs use it for the tenant's day boundary. The bootstrapped default tenant takes `ledger.tenancy.bootstrap.name` / `.timezone` (`JBLINK_DEFAULT_TENANT_NAME` / `_TIMEZONE`).
- **Tenant admin API (new, non-Jblink):** `POST /admin/tenants` `{name, master_key?, settings?}` → 201 `{tenant_id, name, status, master_key (plaintext, only here), created_at}`; `GET /admin/tenants`; `GET /admin/tenants/{id}`; `PATCH /admin/tenants/{id}` `{status?, settings?}`; `POST /admin/tenants/{id}/rotate-master-key` → 200 `{master_key}`. Unknown tenant → 404 `TENANT_NOT_FOUND`.
- **Platform admin:** a JWT carrying role `platform_admin`, or the bootstrap platform key `ledger.security.platform-admin-key` sent as `X-Platform-Key` (local profile convenience). Only this role can use the tenant-management API (`/admin/tenants`, a **new** non-Jblink path). (The backup endpoints it also used are removed, D-102.1.) It runs with the `ledger_admin` DB role.

## 2. Propagating the tenant to the database (RLS)
- `TenantContext` is a `ScopedValue<String>` (Java 25). The auth filter binds it once per request, and every queue consumer and outbox handler binds it once per task.
- **DB binding:** a `DataSource` decorator or jOOQ `ExecuteListener` runs `SELECT set_config('app.tenant_id', ?, true)` at the start of **every** Spring-managed transaction. Implement it as a `TransactionSynchronization` registered by an aspect on `@Transactional`, or with `TransactionTemplate` callbacks.
- Code paths that touch tenant tables without a transaction are **forbidden**. An ArchUnit rule enforces this, and RLS fails closed in any case.
- **Tests:** an integration test proves that tenant A cannot read, update or count tenant B's rows through any repository method.

## 3. Isolation beyond Postgres
| Store | Isolation |
|---|---|
| Redis keys | Every key is prefixed `ledger:{tenantId}:` or embeds `{tenantId}`. Locks, caches, queues (payload carries `tenant_id`), hot-pair state and atomic-batch markers are all covered |
| Rate limits | Buckets are keyed per tenant and per API key |
| Queue fairness | Partition queues are shared, but a per-tenant enqueue quota (`ledger.tenancy.max-pending-per-tenant`) stops a noisy tenant from starving the others |

## 4. Authentication

### 4.1 Spring Security filter chain
```
RequestIdFilter → RequestSizeLimitFilter → RateLimitFilter (Bucket4j) → SecurityHeadersFilter
 → BearerTokenAuthenticationFilter (oauth2ResourceServer.jwt)
 → ApiKeyAuthenticationFilter (X-Jblink-Key)
 → TenantBindingFilter → AuthorizationFilter (scope check)
```
- Public paths: `/`, `/health`, `/actuator/health/**`. `/metrics` needs a bearer token (§7).
  - *As built (ticket 40, confirmed in the 26–40 final review):* `/v3/api-docs/**` is also public while `springdoc.api-docs.enabled` is true, and off under profile `prod` (404; `OpenApiPublishingIT$DisabledInProd`). Accepted: the document carries only route and schema shapes (the same as 05 and Jblink's public routes), never data, and no credential reaches it; production deployments run with `prod`.
- `ledger.security.secure=false` disables auth **only** with profile `local`, and logs a warning at start-up (as Jblink does). **It MUST NOT be allowed with profile `prod`**; start-up fails if it is.

### 4.2 JWT
- Spring Boot `spring.security.oauth2.resourceserver.jwt.issuer-uri` or `jwk-set-uri`.
- Scopes are read from `scope`/`scp`, with values of the form `ledger:<resource>:<action>`, or from a configurable claim holding a list of Jblink-style `resource:action` scopes.
- A JWT with role `tenant_admin` is equivalent to the tenant master key.
- *As built (ticket 12):*
  - JWT is on when `issuer-uri` or `jwk-set-uri` is set, and start-up then requires both `issuer-uri` (`iss` is validated) and `spring.security.oauth2.resourceserver.jwt.audiences` (`aud` must contain one). Tokens must carry `exp`. Bad, expired, foreign-issuer or foreign-audience tokens → 401 `AUTH_INVALID_BEARER_TOKEN`.
  - Claims are looked up literally, then as a dotted path (`ledger.tenant_id` matches `{"ledger":{"tenant_id":…}}` too). Roles come from `ledger.security.jwt.roles-claim` (default `roles`); Jblink-style scopes from the optional `ledger.security.jwt.scopes-claim`.
  - An unknown tenant → 401 `AUTH_MISSING_PRINCIPAL`; a suspended one → 403 `TENANT_SUSPENDED` (read on every request).
  - A scoped JWT is judged as an API key owned by its `sub` with the token's scopes and `exp`, so the scope table, scope-escalation and parent-expiry rules of §4.3 apply unchanged. `platform_admin` without a tenant reaches only `/admin/**`.
  - `JBLINK_GENERATED_BY` is the JWT `sub`; logs and audit lines carry `sub` as the principal.

### 4.3 API keys
Port of `database/api_key.go`, `api/middleware/auth.go:218-312`, `scope.go`.
- **Generation:** 32 random bytes from `SecureRandom`, base64url-encoded. The stored record holds `key_prefix` (the first 16 characters) and `key_hash` (bcrypt cost 10–12). The plaintext is returned only at creation.
- **Lookup:** find candidates by `key_prefix` using the SECURITY DEFINER function, then run `BCrypt.matches`. Check `is_revoked` and `expires_at`. Cache the verified key under `apikey:{prefix}` for 5 minutes (Redisson `RMapCache`). Evict the cache on revoke.
  - *As built (ticket 04):* one Redisson string bucket per key, `ledger:apikey:{prefix}` (the global `ledger:` prefix of ruling 9), TTL 5 minutes. The entry holds the key's id, tenant, owner, scopes, expiry and a SHA-256 digest of the key (never the plaintext or the bcrypt hash), so a hit is checked without bcrypt. Revocation replaces the entry with a 5-minute tombstone after commit, so a verification racing the revoke cannot re-cache the key.
- `last_used_at` is updated asynchronously, batched or debounced to at most once a minute per key.
- **Master key** (per tenant): compared in constant time (`MessageDigest.isEqual`) against the bcrypt hash or an HMAC of the secret. It grants all scopes in its tenant.
- **Key management rules:**
  - A non-master caller can list, create and revoke only keys whose `owner_id` matches its own. Otherwise → `AUTH_CROSS_OWNER_ACCESS`.
  - The master key must send `owner`. Otherwise → `APIKEY_OWNER_REQUIRED`.
  - A key cannot create a key with broader scopes than its own. Otherwise → `AUTH_SCOPE_ESCALATION` (`CanGrantScopes`).

## 5. Authorization (scope model)
Port of `api/middleware/scope.go`.
- A scope is `resource:action`.
  - **Resources:** `ledgers, balances, transactions, balance-monitors, api-keys, reconciliation, metadata, events, *` (`events` added by jledger ticket 10, D-110.1: `GET /events` needs `events:read`; JWT scopes use the same names, e.g. `ledger:events:read`; `accounts` and `search` removed by jledger ticket 04, `backup` by ticket 02, `hooks` by ticket 03, `identities` by ticket 05).
  - **Actions:** `read, write, delete, *`.
- **Mapping a request to a resource:** the first path segment, with these special cases: `refund-transaction` → transactions, `balances-snapshots` → balances, `/{id}/metadata` → metadata. An unknown segment → `AUTH_UNKNOWN_RESOURCE`.
- **Mapping a request to an action:** GET and HEAD → read; POST, PUT and PATCH → write; DELETE → delete.
  - **Exceptions:** `POST /*/filter` needs only read.
- **Implementation:** a custom `AuthorizationManager<RequestAuthorizationContext>` that evaluates these rules. Scopes become `GrantedAuthority` values. Do not scatter `@PreAuthorize` annotations; one central table keeps parity with Jblink.
- **Removed routes** (jledger tickets 02 to 05): `/backup`, `/backup-s3`, `/hooks/**`, `/search/**`, `/multi-search`, `/accounts/**`, `/mocked-account`, `/identities/**` (tokenize and detokenize included), `/balances/{id}/lineage`, `/transactions/{id}/lineage` and `/balances/{id}/identity` are listed in `ScopeMatrix` and answer 404 `GEN_NOT_FOUND` to every authenticated caller (master key, API key or JWT, whatever its scopes), before any scope check. `hooks` and `identities` are no longer scope resources, and the detokenize write rule is gone. Any other unknown segment still gets `AUTH_UNKNOWN_RESOURCE`.
- **Deliberate deviations from Jblink (user ruling of 2026-11-28: security over parity).** Jblink checks only the route's own resource; an API key here also needs the scope of every other resource a request touches. These are checked by the controller (`web.controller.ResourceScopes`, `:write` also grants `:read`; the master key and JWT callers pass), refused with 403 `AUTH_INSUFFICIENT_PERMISSIONS` before anything is stored:
  - (`PUT /balances/{id}/identity` needed `identities:read`, and both detokenize routes `identities:write`; both went with identities, D-105.1.)

## 6. Transport and HTTP hardening
- **TLS:** terminated at the ingress or load balancer in production. Jblink's built-in ACME (CertMagic) is replaced. Spring Boot SSL bundles MAY be used for direct TLS.
- **Security headers** on every response: `X-Content-Type-Options: nosniff`, `X-Frame-Options: DENY`, `Content-Security-Policy: default-src 'none'`, `Cache-Control: no-store`, and HSTS (`max-age=31536000; includeSubDomains`) when the request is HTTPS or has `X-Forwarded-Proto=https`.
- **Rate limiting:** Bucket4j with Redisson-backed distributed buckets.
  - Key: `tenant:apiKey`, falling back to the client IP.
  - Config: `ledger.rate-limit.rps` and `burst`. Jblink defaults to effectively unlimited (5M rps and 10M burst when unset). If only `burst` is set, rps = burst/2; if only `rps` is set, burst = 2×rps.
  - 429 `GEN_RATE_LIMITED`, with a `Retry-After` header.
  - *As built (ticket 12):* the filter runs after authentication (the bucket needs the credential), not before it as §4.1 draws. Keys (ruling 9): `ledger:<tenant>:ratelimit:<api_key_id | master_key | jwt sub>`, `ledger:ratelimit:principal:platform_admin`, `ledger:ratelimit:ip:<remote addr>` for unauthenticated requests. Refused credentials are limited separately, before authentication: an `AuthFailureRateLimitFilter` ahead of the credential filters counts each 401 against `ledger:ratelimit:authfail:<remote addr>` (`ledger.rate-limit.auth-failures.limit`, default 20; `ledger.rate-limit.auth-failures.period`, default 1m; a limit of 0 turns it off). Once that bucket is empty the address gets 429 `GEN_RATE_LIMITED` (with `Retry-After`) before any credential is checked. The address is the request's remote address; `X-Forwarded-For` is not trusted. If Redis fails, the request is let through. Each request takes its token atomically before the credential is checked and gets it back (`addTokens(1)`, never above the burst) unless it is answered 401, so concurrent bad requests cannot all pass on the last remaining token. An IPv6 address is keyed by its /64 prefix in RFC 5952 form (`ledger:ratelimit:authfail:2001:db8:1:2::/64`), so rotating addresses within a /64 does not reset the count; IPv4 is keyed as is, and an IPv4-mapped IPv6 address (`::ffff:1.2.3.4`) as its IPv4 address. *Accepted tradeoff:* clients sharing an address (NAT, one /64) share the bucket, so one client's failures can lock the others out for up to one period. Behind a reverse proxy every request carries the proxy's address; keying on the real client needs a trusted-proxy setup (`server.forward-headers-strategy` with an internal-proxies allowlist), which is out of scope for the laptop deployment. A tenant's `settings.rate_limit` (`{"rps":…, "burst":…}`) overrides the global values, cached 30 s per instance (`ledger.rate-limit.tenant-settings-ttl`). Idle buckets expire after `ledger.rate-limit.bucket-expiry` (3h). Unset limits consult no bucket at all. Health probes are never limited. If Redis fails, the request is allowed and a warning logged.
- **Request size:** `server.tomcat.max-swallow-size` together with a filter that enforces `max-request-body-size`. Multipart is exempt and limited by `spring.servlet.multipart.max-file-size`.
- **CORS:** disabled by default.

## 7. Metrics endpoint
`/metrics` (aliased to `/actuator/prometheus`) requires `Authorization: Bearer <ledger.security.metrics-bearer-token>`.
- Missing token → 401 `AUTH_METRICS_TOKEN_REQUIRED`.
- Wrong token → 401 `AUTH_INVALID_BEARER_TOKEN`.
- Secure mode with no token configured → 403 `AUTH_METRICS_DISABLED`.

## 8. PII tokenization (removed)
> **Removed by jledger ticket 05 (D-105.1, Q8).** Jblink stores no identities, so there is nothing to tokenize: the tokenize and detokenize routes answer 404 `GEN_NOT_FOUND`, the `local` and `aws-kms` key providers, `ledger.tokenization.*`, `JBLINK_TOKENIZATION_SECRET`, `AtRestCipher` and `ledger.tenancy.at-rest-encryption-key` are gone, and V105.1 drops `tenants.tokenization_key_ref`. Products own PII; no PII in `meta_data` (Q8): products own personal data; Jblink stores no identities. This section is kept as history.

Port of `internal/tokenization/tokenization.go`.
- **Algorithm:** AES-256-GCM with a 12-byte random nonce, output as base64(`nonce || ciphertext || tag`). Uses the JCA `Cipher.getInstance("AES/GCM/NoPadding")`.
- **Format-preserving mode:** `FPT:<visible>:<std-token>`, where `visible` keeps a partial value as Jblink does, for example the last 4 digits of a phone number. Port the exact masking rules from `tokenization.go`.
- **Keys:** a per-tenant 32-byte data key, encrypted with a master KEK (envelope encryption) from a `KeyProvider` SPI. Implementations: a `local` provider that reads `ledger.tokenization.secret` (32 bytes, as `JBLINK_TOKENIZATION_SECRET` does) and an `aws-kms` provider. With no key → 403 `IDT_TOKENIZATION_DISABLED`.
- **Tokenizable fields:** `first_name, last_name, other_names, email_address, phone_number, street, post_code`. Any other field → `IDT_FIELD_NOT_TOKENIZABLE`. Tokenizing an already-tokenized field → `IDT_FIELD_ALREADY_TOKENIZED`.
- Detokenize calls are audit-logged with tenant, principal, identity and fields, but never the values.
- *As built (ticket 29):* the property is `ledger.tokenization.local-secret` (ruling 7), mapped from `JBLINK_TOKENIZATION_SECRET`; `ledger.tokenization.provider` is `local` (default) or `aws-kms` (`ledger.tokenization.aws-kms.key-id`, optional `region`, `endpoint`). A tenant's data key is created on first tokenize and stored as `<provider>:<wrapped>` in `tenants.tokenization_key_ref`: `local` seals it with AES-256-GCM and the tenant id as associated data, `aws-kms` encrypts it with the encryption context `{tenant_id}`. No provider, or a reference the configured provider cannot unwrap, is 403 `IDT_TOKENIZATION_DISABLED`. Standard tokens carry no associated data, exactly as Jblink's; tenant separation comes from the per-tenant key. A stored token that fails authentication is 500 `GEN_INTERNAL`. Audit events: `identity_detokenized` (tenant, principal, identity, field names, outcome; also on failure), `identity_tokenized`, `tokenization_key_created`.
- *As built (ticket 29, security review; kept as a deliberate deviation by the user ruling of 2026-11-28, security over parity):* both detokenize routes (`GET /identities/{id}/detokenize/{field}` and `POST /identities/{id}/detokenize`) need `identities:write` or the master key, because they return plaintext (§5 maps a GET to read; this is the one exception). The format-preserving mask departs from Jblink in two ways: every code point that is a letter or digit (`Character.isLetterOrDigit`, not only ASCII) is masked, upper-case letters to `A-Z`, other letters to `a-z`, digits to `0-9`; and the HMAC key is `HKDF-SHA256(data key, info "jblink-ledger/fpt-hmac/v1")` instead of the AES key. Visible parts therefore differ from Jblink's for the same key.

## 9. Webhook signing
Removed by jledger ticket 03 (D-103.1/D-103.2). Jblink sends no webhooks, so it signs nothing.

## 10. SSRF protection (reconciliation URL upload)
- The host must match `ledger.reconciliation.upload-domain-whitelist`. An empty list denies everything.
- The check is repeated on every redirect.
- Hosts that resolve to private, loopback or link-local addresses are rejected.
- Timeout `upload-url-timeout` (30 s).
- As built (ticket 35, `integration.net`): `OutboundUrlGuard` checks the URL and resolves the host once; `PinnedHttpClient` connects only to the approved addresses (Host header, SNI and certificate check keep the URL's host), so DNS rebinding cannot move the connection. `AddressPolicy.PUBLIC_ONLY` also refuses 192.0.0.0/24, 198.18.0.0/15 and 240.0.0.0/4; for IPv6 it is deny-by-default (global unicast 2000::/3 only, minus 2001::/23, 2001:db8::/32, 2002::/16 and 3fff::/20) and judges the IPv4 inside ::ffff:0:0/96 and 64:ff9b::/96 by the IPv4 rules. One deadline bounds connect, TLS, response head and body; the head is capped at 5 interim responses and 16 KiB.

## 11. Secrets and audit
- Secrets (DB, Redis, master keys) come from environment variables or the platform secret store (Spring Cloud Vault or Kubernetes secrets). They are never stored in `application.yml` in VCS.
- **Audit:** the `transaction_journal` DB trigger, plus a structured application audit log for auth failures, key create and revoke, tenant admin actions (detokenize calls went with identities, D-105.1).
