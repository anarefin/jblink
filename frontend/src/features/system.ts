import type { FeatureSpec } from './types';

/**
 * Source of truth: src/main/java/com/jblink/ledger/web/controller/RootController.java (GET /, /health),
 * src/main/java/com/jblink/ledger/app/observability/MetricsAliasController.java (GET /metrics → /actuator/prometheus),
 * the security package (SecurityConfiguration: public routes; the X-Forwarded-Client-Cert identity
 * Envoy forwards after checking the caller's client certificate, and the per-SPIFFE-ID roles).
 */
export const system: FeatureSpec = {
  slug: 'system',
  title: 'System & auth',
  group: 'Start here',
  icon: 'ShieldCheck',
  tagline: 'Health checks, how callers prove who they are, and clean-up.',
  intro: `This page answers two questions: **is Jblink running?** and **how does the ledger know who is calling?** The health, readiness and OpenAPI routes need no role, so any caller Envoy lets in can read them.

**Identity = a client certificate.** The ledger has no API keys or passwords. Every caller connects to **Envoy** (\`https://localhost:8443\`) with its own client certificate; this is **mTLS** (mutual TLS). Envoy checks the certificate against the project's certificate authority and passes the caller's **SPIFFE ID** (a name like \`spiffe://jblink.local/console\`) to the ledger. The ledger then gives that name its **roles**: \`poster\` (move money), \`reader\` (read), \`admin\` (\`/admin/**\`) and \`ops_recon\` (reconciliation). This console calls as \`spiffe://jblink.local/console\`, which has all four. \`GET /metrics\` also needs \`Authorization: Bearer <metrics token>\`.

**No certificate vs 403:** a caller without a valid certificate never reaches the ledger: Envoy refuses the TLS connection, so there is no HTTP status at all (pick "No certificate" in the credential switcher to see it). 403 \`AUTH_INSUFFICIENT_PERMISSIONS\` means "I know who you are, but your roles do not allow this".

Use the credential switcher in the top bar to change how the console calls on any request.`,
  diagram: `caller ──(client certificate)──► Envoy :8443 ── checks it against the dev CA
                                    │ invalid / missing → connection refused (no HTTP status)
                                    ▼ valid
                       X-Forwarded-Client-Cert: spiffe://jblink.local/<name>
                                    ▼
                       ledger: SPIFFE ID → roles (poster, reader, admin, ops_recon)
                                    │ role missing → 403 AUTH_INSUFFICIENT_PERMISSIONS
                                    ▼ allowed → answered`,
  concepts: ['mtls', 'spiffe-id', 'role', 'envoy', 'error-envelope', 'rate-limit'],
  folders: ['00', '01', '19'],
  related: ['admin', 'ledgers'],
  endpoints: [
    {
      id: 'root',
      title: 'Ping the server',
      method: 'GET',
      path: '/',
      summary: 'Answers the plain string "server running..." if the HTTP server is up.',
      details: 'This is the cheapest possible check. It does not touch the database, so a 200 here only proves the process is listening.',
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
      successStatus: 200,
      fields: [],
    },
    {
      id: 'metrics',
      title: 'Prometheus metrics',
      method: 'GET',
      path: '/metrics',
      summary: 'Returns Prometheus metrics in text format (request counts, latencies, JVM stats).',
      details: 'This is an alias of `/actuator/prometheus`. It needs `Authorization: Bearer <metrics token>` (the `JBLINK_METRICS_TOKEN` setting) on top of the certificate, and the console sends it when the credential is "Console identity + metrics token".',
      credential: 'metrics',
      successStatus: 200,
      tips: [
        'Switch the credential to "Console identity (mTLS)" (certificate but no token) to see 401 AUTH_METRICS_TOKEN_REQUIRED.',
        'The answer is plain text, not JSON, so it is shown as raw text.',
      ],
      fields: [],
    },
    {
      id: 'auth-check',
      title: 'Test your identity',
      method: 'GET',
      path: '/ledgers',
      summary: 'Makes one cheap call that needs the reader role, so you can see how each credential is treated.',
      details:
        'Send it once with each credential in the switcher. **Console identity (mTLS)** gets 200: Envoy accepted the console certificate and the ledger gave `spiffe://jblink.local/console` the reader role. **No certificate** never gets an HTTP answer: Envoy refuses the TLS connection, and the console reports that the backend could not be reached.',
      successStatus: 200,
      tips: [
        'Error bodies use the standard envelope: {"error": "...", "error_detail": {"code", "message", "details"}}.',
        'To call it from a terminal: curl --cert dev-certs/console.pem --key dev-certs/console-key.pem --cacert dev-certs/ca.pem https://localhost:8443/ledgers?limit=1',
      ],
      fields: [
        { name: 'limit', label: 'Limit', in: 'query', kind: 'number', help: 'How many ledgers to return. 1 is enough for an identity check.', default: 1, example: 1 },
      ],
    },
  ],
};
