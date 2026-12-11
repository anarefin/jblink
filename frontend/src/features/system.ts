import type { FeatureSpec } from './types';

/**
 * Source of truth: ledger-web/.../controller/RootController.java (GET /, /health),
 * ledger-app/.../observability/MetricsAliasController.java (GET /metrics → /actuator/prometheus),
 * ledger-security/.../config/SecurityConfiguration.java (public routes, /admin, backups),
 * ledger-security/.../filter/CredentialAuthenticationFilter.java (X-Jblink-Key, X-Platform-Key) and
 * AuthFailureRateLimitFilter.java (20 refused credentials per minute → 429).
 */
export const system: FeatureSpec = {
  slug: 'system',
  title: 'System & auth',
  group: 'Start here',
  icon: 'ShieldCheck',
  tagline: 'Health checks, credentials, and clean-up.',
  intro: `This page answers two questions: **is Jblink running?** and **how do I prove who I am?** The health, readiness and OpenAPI routes are public, so they work with no credential at all.

Almost every other call needs a header. A **tenant** (one customer's isolated set of books) is reached with \`X-Jblink-Key\`. That header holds either the tenant's **master key**, which looks like \`mk_<tenant_id>_<secret>\` and may do anything, or an **API key** you minted on the API keys page, which may only do what its scopes allow. The platform operator uses a separate \`X-Platform-Key\` for \`/admin/**\` and \`/backup\`. Tenant keys are refused there, and the platform key is refused on tenant routes because it belongs to no tenant. \`GET /metrics\` takes \`Authorization: Bearer <token>\` instead.

**401 vs 403:** 401 means "I don't know who you are". The credential is missing (\`AUTH_MISSING_API_KEY\`), wrong (\`AUTH_INVALID_API_KEY\`) or expired (\`AUTH_EXPIRED_API_KEY\`). 403 means "I know who you are, but you may not do this". Examples are an API key without the right scope (\`AUTH_INSUFFICIENT_PERMISSIONS\`), a tenant key on \`/admin\`, or a suspended tenant (\`TENANT_SUSPENDED\`).

**Brute-force guard:** each client address may get only **20 refused credentials per minute**. After that, every protected call from that address answers **429 \`GEN_RATE_LIMITED\`** with a \`Retry-After\` header, even calls with a good key, until the bucket refills. The console proxy is one address, so hammering the "Invalid key" credential locks the whole console out for a minute. Use the credential switcher in the top bar to change who you are on any request.`,
  diagram: `request ──► public route? (/, /health, /actuator/health/**, /v3/api-docs)
               │ yes → answered, no credential needed
               ▼ no
   X-Platform-Key ──► /admin/**, /backup*      (else 401/403)
   X-Jblink-Key   ──► mk_<tenant>_<secret> → master key: everything in the tenant
                  └─► anything else         → API key: only its scopes (else 403)
   nothing        ──► 401 AUTH_MISSING_API_KEY
   >20 refusals/min from one address ──► 429 GEN_RATE_LIMITED`,
  concepts: ['tenant', 'master-key', 'api-key', 'platform-key', 'scope', 'error-envelope', 'rate-limit'],
  folders: ['00', '01', '19'],
  related: ['api-keys', 'admin', 'ledgers'],
  endpoints: [
    {
      id: 'root',
      title: 'Ping the server',
      method: 'GET',
      path: '/',
      summary: 'Answers the plain string "server running..." if the HTTP server is up.',
      details: 'This is the cheapest possible check. It does not touch the database, so a 200 here only proves the process is listening.',
      credential: 'none',
      successStatus: 200,
      fields: [],
    },
    {
      id: 'health',
      title: 'Health check',
      method: 'GET',
      path: '/health',
      summary: 'Reports {"status":"UP"} when Jblink and its database are healthy, or 503 when they are not.',
      details: 'Load balancers and docker-compose health checks call this route. It is public.',
      credential: 'none',
      successStatus: 200,
      fields: [],
    },
    {
      id: 'readiness',
      title: 'Readiness probe',
      method: 'GET',
      path: '/actuator/health/readiness',
      summary: 'The Spring Boot readiness probe: UP once Jblink has finished starting and can take traffic.',
      details: 'Kubernetes-style orchestrators use readiness to decide when to send requests. During start-up or shutdown it answers 503 OUT_OF_SERVICE.',
      credential: 'none',
      successStatus: 200,
      fields: [],
    },
    {
      id: 'openapi',
      title: 'OpenAPI document',
      method: 'GET',
      path: '/v3/api-docs',
      summary: 'Returns the machine-readable OpenAPI 3.1 description of every Jblink endpoint.',
      details: 'Import it into Postman, Insomnia or a code generator to get a typed client. It is public.',
      credential: 'none',
      successStatus: 200,
      fields: [],
    },
    {
      id: 'metrics',
      title: 'Prometheus metrics',
      method: 'GET',
      path: '/metrics',
      summary: 'Returns Prometheus metrics in text format (request counts, latencies, JVM stats).',
      details: 'This is an alias of `/actuator/prometheus`. It needs `Authorization: Bearer <metrics token>`, not a tenant key, and the console sends it when the credential is "Metrics token".',
      credential: 'metrics',
      successStatus: 200,
      tips: [
        'Switch the credential to "No credential" to see 401 AUTH_METRICS_TOKEN_REQUIRED.',
        'The answer is plain text, not JSON, so it is shown as raw text.',
      ],
      fields: [],
    },
    {
      id: 'auth-check',
      title: 'Test a credential',
      method: 'GET',
      path: '/ledgers',
      summary: 'Makes one cheap protected call so you can see how each credential is treated.',
      details:
        'Send it once with each credential in the switcher. **Master key** gets 200. **No credential** gets 401 `AUTH_MISSING_API_KEY`. **Invalid key** gets 401 `AUTH_INVALID_API_KEY`. **Platform key** gets 401 `AUTH_MISSING_PRINCIPAL`, because the platform key belongs to no tenant. An **API key** without `ledgers:read` gets 403 `AUTH_INSUFFICIENT_PERMISSIONS`.',
      credential: 'master',
      successStatus: 200,
      tips: [
        'Every refused credential counts toward the limit of 20 per minute per address. Past it, all protected calls answer 429 for a while.',
        'Error bodies use the standard envelope: {"error": "...", "error_detail": {"code", "message", "details"}}.',
      ],
      fields: [
        { name: 'limit', label: 'Limit', in: 'query', kind: 'number', help: 'How many ledgers to return. 1 is enough for a credential check.', default: 1, example: 1 },
      ],
    },
  ],
};
