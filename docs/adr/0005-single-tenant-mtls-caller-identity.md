# Single-tenant ledger with mTLS caller identity

Status: accepted, 2026-12-11. Supersedes in part ADR 0004 (uniqueness on `(tenant_id, reference)` is now `reference` alone) and decisions A-5, A-6, A-14, D-8, D-10, D-109.1 and D-119.1 of the spec.

## Context

Jblink is an internal system of record. It sits behind the company's API gateway and is never called by customers directly. Until now it was built as a multi-tenant service: every table carried `tenant_id`, PostgreSQL row-level security (RLS) kept tenants apart, and a caller proved who it was with a credential the ledger checked itself (a tenant master key `mk_<tenant>_<secret>`, an API key, a JWT, or the `X-Platform-Key`). Later a "gateway mode" (D-119.1) let the ledger trust `X-Jblink-Tenant` / `-Subject` / `-Roles` / `-Scopes` headers set by the gateway and protected by one shared secret, because a bcrypt check on every request capped throughput.

Two problems came out of that:

- **Multi-tenancy was not needed.** Every planned deployment (an MFS or wallet operator) runs one ledger for one business. Tenancy still cost us an extra column and index prefix on every table, an RLS policy and `set_config('app.tenant_id')` on every transaction, a second connection pool for the `ledger_admin` role, a per-tenant event counter that serialised writes, and a per-tenant timezone for every daily job.
- **A header on a "private network" is not an identity.** In gateway mode anything that can reach the ledger and knows (or steals) one static secret can post money as anyone: a compromised pod, a server-side request forgery (SSRF) bug in another service, or an internal tool. Nothing proves which service sent a request, so the audit trail cannot either.

## Decision

1. **The ledger is single-tenant.** The `tenants` table, `tenant_id` on every table, RLS, the `ledger_admin` role and its pool, `/admin/tenants`, master keys, API keys (`/api-keys`, `api_keys`), `X-Jblink-Key`, `X-Platform-Key`, JWT bearer auth, gateway mode (`JBLINK_AUTH_MODE`, the `X-Jblink-*` identity headers, `JBLINK_GATEWAY_SHARED_SECRET`) and `JBLINK_DEFAULT_TENANT_*` are removed.
   - Uniques that were per tenant are now global: the idempotency key `reference`, indicator plus currency, the hash chain `chain_seq` (one chain), `eod_runs.business_date`, outbox dedup and event dedup. The event feed has one gap-free `seq`.
   - The business timezone for end of day, daily jobs and statements is one setting, `JBLINK_TIMEZONE` (default `UTC`).
   - Redis keys are no longer prefixed by tenant. CDC consumers no longer filter on `tenant_id`, and the `jblink_cdc` role no longer bypasses RLS, because there is no RLS.
2. **Callers are authenticated only by mutual TLS (mTLS) with SPIFFE IDs.** Each calling service holds a short-lived X.509 certificate whose SAN carries a SPIFFE ID such as `spiffe://jblink.local/gateway`.
   - A proxy in front of the ledger verifies the certificate and passes it on in the `X-Forwarded-Client-Cert` (XFCC) header. The production reference is Istio: STRICT `PeerAuthentication`, an `AuthorizationPolicy` allow-list of principals, the Envoy sidecar forwarding XFCC with `SANITIZE_SET` (any XFCC the client sent is replaced), and a default-deny `NetworkPolicy`. Manifests are in `deploy/istio/`. The production platform is not decided yet.
   - Local development uses docker compose only: an Envoy container terminates mTLS on port 8443 with dev certificates from `scripts/dev-certs.sh` (written to `dev-certs/`).
   - The ledger reads the closest-hop `URI=spiffe://...` from XFCC, and trusts XFCC only from `ledger.security.trusted-proxy-cidrs` (`JBLINK_TRUSTED_PROXY_CIDRS`). It maps the SPIFFE ID to roles with `ledger.security.callers` (a list of `{spiffe-id, roles}`). Missing or untrusted XFCC is 401 `AUTH_MISSING_PRINCIPAL`; an unknown SPIFFE ID or a missing role is 403.
   - Roles: `poster` (create, commit, void and reverse transactions, inflight and bulk included), `reader` (every GET and read query), `ops_recon` (reconciliation and matching rules), `admin` (everything, `/admin/**` included: verify-chain, exports, self-recon).
   - The SPIFFE ID is recorded as the actor in the audit trail and the journal.
   - Dev identities: `gateway` (poster, reader), `admin` (admin), `recon` (ops_recon), `console` (all roles, used by the test console), `k6` (poster, reader), all under `spiffe://jblink.local/`.

## Consequences

- **Breaking change** for every caller: drop `X-Jblink-Key`, `X-Platform-Key`, bearer tokens and the gateway headers, and call through the mTLS proxy with a client certificate whose SPIFFE ID is listed in `ledger.security.callers`.
- **History was rewritten.** There is no production data, so the Flyway migrations were edited in place instead of adding a migration that drops tenancy. Every existing dev database must be recreated: `docker compose down -v`, then start again. A database migrated by an older build fails start-up with a Flyway checksum mismatch.
- The ledger no longer verifies a credential per request (no bcrypt), so the throughput cap that motivated gateway mode is gone without trusting a plain header.
- Identity is cryptographic and rotated automatically by the mesh, and each request can be tied to the service that sent it (non-repudiation). This follows NIST SP 800-207 (zero trust: authenticate every request, never trust the network location) and PCI DSS v4 (strong authentication for system components, attributable audit trails).
- Running Jblink now needs a proxy that does mTLS and sets XFCC. Without one, every request is 401. Calling the app port directly (5001) is only possible from the trusted proxy addresses.
- Serving several businesses means running several ledgers, each with its own database.
- Historical documents (benchmark results in `docs/perf-baseline.md`, older ADRs, changelog entries) still mention tenants. They carry a note pointing here instead of being rewritten.

## Considered Options

- **Gateway header plus a shared secret** (the D-119.1 gateway mode): cheap and fast, but the secret is static and shared, so anything that obtains it can act as any caller, and the ledger cannot tell which service sent a request. Rejected.
- **Spring Boot terminating TLS in the app** (client-certificate auth in the ledger itself): no proxy needed, but every replica manages keystores and rotation, and it duplicates what the mesh already does. Rejected for now; it remains an option for VM deployments without a mesh.
- **Keeping multi-tenancy**: no deployment needs it, and it costs a column, an RLS policy and a session setting on every query, a second pool, a per-tenant serialising counter and per-tenant scheduling. Rejected.
