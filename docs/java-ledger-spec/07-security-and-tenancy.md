# 07: Security and caller identity

> Decision record: ADR 0005 (`docs/adr/0005-single-tenant-mtls-caller-identity.md`). The ledger is **single-tenant** and callers are authenticated **only by mTLS**. There are no tenants, API keys, master keys, JWTs, platform key or gateway header mode. See [GLOSSARY.md](../../GLOSSARY.md) for the terms below.

## 1. Model in one paragraph
Jblink is an internal system of record that sits behind the company gateway. Every caller (the gateway, an admin tool, the reconciliation job, the test console, the load-test runner) has its own **client certificate**. Its connection to the ledger uses **mTLS** (mutual TLS: the server proves who it is to the client *and* the client proves who it is to the server, both with certificates). Each certificate carries a **SPIFFE ID**, a URI name such as `spiffe://jblink.local/gateway` that names the workload, not a person. A proxy in front of the ledger checks the certificate; the ledger maps the SPIFFE ID to a set of **roles**, and the roles decide which routes the caller may use.

Why: trusting a plain header on a "private network" lets any compromised pod, SSRF bug or internal tool post money as anyone. mTLS gives each caller a cryptographic, automatically rotated identity that cannot be forged by sending a header, and the identity recorded on every write gives non-repudiation (zero-trust as in NIST SP 800-207; PCI DSS v4).

## 2. mTLS termination and the XFCC header
The Spring Boot app does **not** terminate TLS itself. A proxy next to it does, and hands the verified identity to the app in the `X-Forwarded-Client-Cert` header (**XFCC**: a header in which Envoy writes facts about the client certificate it verified, such as `By=...;Hash=...;URI=spiffe://jblink.local/gateway`).

| Environment | Who terminates mTLS | Notes |
|---|---|---|
| Production (reference design) | **Istio** Envoy sidecar | `PeerAuthentication` in `STRICT` mode (plain-text connections are refused); an `AuthorizationPolicy` that allows only the listed principals (SPIFFE IDs); the sidecar forwards XFCC with `SANITIZE_SET` (any XFCC header the client sent is removed and replaced with the proxy's own); a default-deny `NetworkPolicy`. Manifests: `deploy/istio/`. The production platform is not decided yet; Istio is the reference. |
| Local development | **Envoy** container in docker compose, port **8443** | Local development uses only docker compose, never Kubernetes. Certificates come from `scripts/dev-certs.sh` (written to `dev-certs/`). Envoy also uses `SANITIZE_SET`. |

Local example (the certificate file names are placeholders and may differ; check `dev-certs/` after running the script):
```bash
scripts/dev-certs.sh
curl --cert dev-certs/gateway.pem --key dev-certs/gateway-key.pem --cacert dev-certs/ca.pem https://localhost:8443/ledgers
```

**Trust rules in the app:**
- The app reads XFCC **only** when the request's remote address is inside `ledger.security.trusted-proxy-cidrs` (`JBLINK_TRUSTED_PROXY_CIDRS`), that is, when it came from the proxy. From any other address the header is ignored, so a caller that bypasses the proxy has no identity.
- It takes the `URI=spiffe://...` value of the **closest hop** (the element the nearest proxy added). Earlier elements are never used.
- No XFCC, no SPIFFE URI in it, or XFCC from an untrusted address → **401 `AUTH_MISSING_PRINCIPAL`**.

## 3. Caller to role mapping (`ledger.security.callers`)
`ledger.security.callers` is a list of `{spiffe-id, roles}` entries. A SPIFFE ID that is not in the list has no roles.

Development identities:

| SPIFFE ID | Roles | Used by |
|---|---|---|
| `spiffe://jblink.local/gateway` | `poster`, `reader` | The gateway that fronts product traffic |
| `spiffe://jblink.local/admin` | `admin` | Operator tooling |
| `spiffe://jblink.local/recon` | `ops_recon` | Reconciliation jobs |
| `spiffe://jblink.local/console` | all roles | The test console |
| `spiffe://jblink.local/k6` | `poster`, `reader`, `admin` | The k6 load tests (`admin` only because their setup creates ledgers) |

Production identities are configured per deployment in the same property.

## 4. Roles and what each may call
| Role | May call |
|---|---|
| `poster` | Create, commit and void transactions, including inflight and bulk (`POST /transactions`, `POST /transactions/bulk`, `PUT /transactions/inflight/{id}`, `POST /transactions/inflight/bulk/commit` and `/void`), refunds and reversals (`POST /refund-transaction/{id}`), `POST /transactions/recover`. Also creating balances, `POST /balances-snapshots` and `POST /{id}/metadata`. Not creating or updating ledgers or balance monitors: those are `admin` (see `Role` and `ScopeMatrix`) |
| `reader` | Every `GET` route and the read-query routes (`POST /*/filter`), including `GET /events` and metadata history |
| `ops_recon` | `/reconciliation/**`: uploads, matching rules, runs and results |
| `admin` | Everything, including creating and updating ledgers and balance monitors, and `/admin/**` (`verify-chain`, exports, self-recon run) |

- One central route table decides the role for each route; do not scatter `@PreAuthorize` annotations.
- **Removed routes** (jledger tickets 02 to 05): `/backup`, `/backup-s3`, `/hooks/**`, `/search/**`, `/multi-search`, `/accounts/**`, `/mocked-account`, `/identities/**`, `/balances/{id}/lineage`, `/transactions/{id}/lineage` and `/balances/{id}/identity` answer 404 `GEN_NOT_FOUND` to every authenticated caller, before any role check.

## 5. 401 and 403
| Situation | Answer |
|---|---|
| No usable identity (§2) | 401 `AUTH_MISSING_PRINCIPAL` |
| SPIFFE ID not in `ledger.security.callers` | 403 `AUTH_INSUFFICIENT_PERMISSIONS` |
| Known SPIFFE ID whose roles do not allow the route | 403 `AUTH_INSUFFICIENT_PERMISSIONS` |

Both are written in the standard error envelope (06 §1) by Spring Security's `AuthenticationEntryPoint` and `AccessDeniedHandler`.

- Public paths: `/`, `/health`, `/actuator/health/**`. `/metrics` needs the metrics token (§8).
  - *As built (ticket 40):* `/v3/api-docs/**` is also public while `springdoc.api-docs.enabled` is true, and off under profile `prod` (404; `OpenApiPublishingIT$DisabledInProd`). Accepted: the document carries only route and schema shapes, never data.
- `ledger.security.secure=false` disables auth **only** with profile `local`, and logs a warning at start-up. **It MUST NOT be allowed with profile `prod`**; start-up fails if it is.

## 6. Actor in the audit trail and journal
The caller's SPIFFE ID is the **actor**. It is written to the application audit log and to the transaction journal for every write, and it is the `principal` in logs (09 §4). This is what makes a posting traceable to the workload that made it.

## 7. Transport and HTTP hardening
- **TLS:** terminated by the proxy (§2). Spring Boot terminating TLS itself was rejected for now (it may come later for VM deployments, ADR 0005).
- **Security headers** on every response: `X-Content-Type-Options: nosniff`, `X-Frame-Options: DENY`, `Content-Security-Policy: default-src 'none'`, `Cache-Control: no-store`, and HSTS (`max-age=31536000; includeSubDomains`) when the request is HTTPS or has `X-Forwarded-Proto=https`.
- **Rate limiting:** Bucket4j with Redisson-backed distributed buckets.
  - Key: the authenticated caller (SPIFFE ID), falling back to the client address for unauthenticated requests. Keys start with `ledger:ratelimit:`.
  - Config: `ledger.rate-limit.rps` and `burst`. Jblink defaults to effectively unlimited (5M rps and 10M burst when unset). If only `burst` is set, rps = burst/2; if only `rps` is set, burst = 2×rps.
  - 429 `GEN_RATE_LIMITED`, with a `Retry-After` header.
  - Refused requests (401) are also counted per remote address in `ledger:ratelimit:authfail:<address>` (`ledger.rate-limit.auth-failures.limit`, default 20; `.period`, default 1m; 0 turns it off). Once that bucket is empty the address gets 429 before identity is checked. An IPv6 address is keyed by its /64 prefix. If Redis fails, the request is let through and a warning logged. Idle buckets expire after `ledger.rate-limit.bucket-expiry` (3h). Health probes are never limited.
- **Request size:** `server.tomcat.max-swallow-size` together with a filter that enforces `max-request-body-size`. Multipart is exempt and limited by `spring.servlet.multipart.max-file-size`.
- **CORS:** disabled by default.

## 8. Metrics endpoint
`/metrics` (aliased to `/actuator/prometheus`) requires the scrape token `ledger.security.metrics-bearer-token` in the `Authorization` header.
- Missing token → 401 `AUTH_METRICS_TOKEN_REQUIRED`.
- Wrong token → 401.
- Secure mode with no token configured → 403 `AUTH_METRICS_DISABLED`.

## 9. Redis
Redis is shared by the ledger only, so keys carry no tenant part: they start with `ledger:` (for example `ledger:monitors:{balanceId}`, `ledger:ratelimit:...`). Locks, caches, queues, hot-pair state and atomic-batch markers all use this prefix. There is no per-caller isolation inside Redis; access to Redis itself is protected at the network level.

## 10. PII tokenization (removed)
> **Removed by jledger ticket 05 (D-105.1, Q8).** Jblink stores no identities, so there is nothing to tokenize: the tokenize and detokenize routes answer 404 `GEN_NOT_FOUND`, and the key providers and `ledger.tokenization.*` settings are gone. Products own PII; no PII in `meta_data` (Q8).

## 11. Webhook signing
Removed by jledger ticket 03 (D-103.1/D-103.2). Jblink sends no webhooks, so it signs nothing.

## 12. SSRF protection (reconciliation URL upload)
- The host must match `ledger.reconciliation.upload-domain-whitelist`. An empty list denies everything.
- The check is repeated on every redirect.
- Hosts that resolve to private, loopback or link-local addresses are rejected.
- Timeout `upload-url-timeout` (30 s).
- As built (ticket 35, `integration.net`): `OutboundUrlGuard` checks the URL and resolves the host once; `PinnedHttpClient` connects only to the approved addresses (Host header, SNI and certificate check keep the URL's host), so DNS rebinding cannot move the connection. `AddressPolicy.PUBLIC_ONLY` also refuses 192.0.0.0/24, 198.18.0.0/15 and 240.0.0.0/4; for IPv6 it is deny-by-default (global unicast 2000::/3 only, minus 2001::/23, 2001:db8::/32, 2002::/16 and 3fff::/20) and judges the IPv4 inside ::ffff:0:0/96 and 64:ff9b::/96 by the IPv4 rules. One deadline bounds connect, TLS, response head and body; the head is capped at 5 interim responses and 16 KiB.

## 13. Secrets and audit
- Secrets (DB, Redis, metrics token, private keys of certificates) come from environment variables, mounted files or the platform secret store. They are never stored in `application.yml` in VCS. In production, Istio issues and rotates workload certificates; the dev certificates in `dev-certs/` are for local use only.
- **Audit:** the `transaction_journal` DB trigger, plus a structured application audit log for refused calls (401/403) and admin actions, each with the caller's SPIFFE ID (§6).
