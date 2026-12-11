import type { FeatureSpec } from './types';

/**
 * Source of truth: ledger-web/.../controller/AdminTenantController.java, AdminChainController.java,
 * AdminSelfReconController.java, dto/request/CreateTenantRequest.java and UpdateTenantRequest.java.
 * Every route here is platform-admin only (SecurityConfiguration: /admin/**), except
 * POST /admin/self-recon/run, which a tenant master key may call for its own tenant (D-112.2).
 */
const DEFAULT_TENANT_WARNING =
  'Never do this to the tenant named "default". The console runs on its master key, so suspending or rotating it breaks every page until the database is reset.';

const TIMEZONE_HELP =
  'The tenant\'s local timezone, as an IANA zone ID such as Asia/Dhaka, Asia/Kolkata or Europe/London. It decides where the tenant\'s day starts and ends for the daily jobs (end-of-day balance snapshots and the self-reconciliation check). It does not change any timestamp in the API: those stay in UTC. Leave it empty for Asia/Dhaka.';

export const admin: FeatureSpec = {
  slug: 'admin',
  title: 'Platform admin',
  group: 'Platform',
  icon: 'ShieldCheck',
  tagline: 'Tenants, hash-chain verification and self-reconciliation.',
  intro: `These are the operator's tools. They are not used by a tenant's app; they are used by whoever runs the Jblink installation. Each **tenant** is a fully isolated set of books with its own ledgers, balances, keys and hash chain. Here you create tenants, suspend them, rotate their master keys, and prove their transaction history has not been tampered with. (The old backup routes are removed; back up with your PostgreSQL tooling instead.)

Every route needs the **platform key**, sent as \`X-Platform-Key\`. It is set by \`LEDGER_SECURITY_PLATFORM_ADMIN_KEY\` on the server, and the console sends it when the credential is "Platform key". A tenant master key or API key is refused with **403 \`AUTH_INSUFFICIENT_PERMISSIONS\`**, and a wrong platform key with **401 \`AUTH_INVALID_API_KEY\`**.

Every tenant also has a **timezone** (default **Asia/Dhaka**). Jblink's daily jobs, such as end-of-day balance snapshots, use it to decide when the tenant's day ends. All timestamps in requests and answers stay in UTC.

**Careful:** the console itself runs as the tenant named **"default"**. Create a fresh tenant here and practise suspend and rotate on that one. Never use them on "default".`,
  diagram: `X-Platform-Key ──► /admin/tenants             create · list · get · suspend · rotate key
                ├─► /admin/verify-chain        re-hash every tenant's transaction chain
                ├─► /admin/self-recon/run      recompute every balance from its transactions
                └─► /admin/exports             CSV of a tenant's transactions + snapshots → MinIO`,
  concepts: ['platform-key', 'tenant', 'master-key', 'hash-chain', 'self-recon', 'error-envelope'],
  folders: ['18', '25', '26'],
  related: ['system', 'api-keys'],
  requires: {
    kind: 'platform',
    message:
      'Every call on this page uses the platform admin key (X-Platform-Key, set by LEDGER_SECURITY_PLATFORM_ADMIN_KEY on the ledger service). If it is not configured, these calls answer 401.',
  },
  endpoints: [
    {
      id: 'create-tenant',
      title: 'Create a tenant',
      method: 'POST',
      path: '/admin/tenants',
      summary: 'Creates a new isolated tenant and returns its id (tnt_…) and its master key, shown only this once.',
      details: 'The answer has `master_key` in the form `mk_<tenant_id>_<secret>`. Only a hash is stored, so save it now. If you lose it, use **Rotate master key**.',
      credential: 'platform',
      successStatus: 201,
      tips: [
        'A missing name is 400 GEN_VALIDATION_ERROR.',
        'A timezone that is not an IANA zone ID (for example "+06:00", "UTC+6" or a typo) is 400 TENANT_INVALID_TIMEZONE.',
      ],
      fields: [
        { name: 'name', label: 'Name', in: 'body', kind: 'text', required: true, help: 'The tenant\'s display name, e.g. the customer company. Up to 255 characters.', example: 'Acme {{run}}' },
        { name: 'timezone', label: 'Timezone', in: 'body', kind: 'text', help: TIMEZONE_HELP, example: 'Asia/Dhaka', placeholder: 'Asia/Dhaka' },
        { name: 'master_key', label: 'Master key secret', in: 'body', kind: 'text', help: 'Choose the secret part yourself. Leave it empty and a strong one is generated, which is usually what you want.', advanced: true },
        { name: 'settings', label: 'Settings', in: 'body', kind: 'json', help: 'Per-tenant settings, e.g. a request rate limit {"rate_limit": {"rps": 50, "burst": 100}}.', example: { rate_limit: { rps: 50, burst: 100 } }, advanced: true },
      ],
    },
    {
      id: 'list-tenants',
      title: 'List tenants',
      method: 'GET',
      path: '/admin/tenants',
      summary: 'Lists tenants with their status, timezone, settings and creation time, with paging.',
      credential: 'platform',
      successStatus: 200,
      tips: ['Try it with the master key to see 403 AUTH_INSUFFICIENT_PERMISSIONS: tenant keys are refused on /admin.'],
      fields: [
        { name: 'limit', label: 'Limit', in: 'query', kind: 'number', help: 'How many tenants to return (1–100).', default: 20, example: 20 },
        { name: 'offset', label: 'Offset', in: 'query', kind: 'number', help: 'How many to skip — for paging.', example: 0, advanced: true },
      ],
    },
    {
      id: 'get-tenant',
      title: 'Get a tenant',
      method: 'GET',
      path: '/admin/tenants/{id}',
      summary: 'Fetches one tenant. The master key is never shown.',
      credential: 'platform',
      successStatus: 200,
      tips: ['An unknown id is 404 TENANT_NOT_FOUND.'],
      fields: [
        { name: 'id', label: 'Tenant', in: 'path', kind: 'ref', ref: 'tenant', required: true, help: 'The tenant id (starts with tnt_).', example: '{{new_tenant_id}}' },
      ],
    },
    {
      id: 'update-tenant',
      title: 'Suspend / update a tenant',
      method: 'PATCH',
      path: '/admin/tenants/{id}',
      summary: 'Changes a tenant\'s status (ACTIVE or SUSPENDED), timezone or settings. Fields you leave out stay as they are.',
      details:
        'A **SUSPENDED** tenant\'s keys stop working at once: every call answers 403 `TENANT_SUSPENDED`. Set it back to ACTIVE to undo. Jblink no longer has tenant webhook settings: sending `webhook_url`, `webhook_secret` or `webhook_headers` is refused with 400 `GEN_VALIDATION_ERROR`.',
      credential: 'platform',
      successStatus: 200,
      destructive: true,
      tips: [
        DEFAULT_TENANT_WARNING,
        'Any status other than ACTIVE or SUSPENDED is 400 GEN_VALIDATION_ERROR.',
        'Changing only the timezone is safe: it moves the tenant\'s day boundary for the next daily job, nothing else. A bad zone is 400 TENANT_INVALID_TIMEZONE.',
      ],
      fields: [
        { name: 'id', label: 'Tenant', in: 'path', kind: 'ref', ref: 'tenant', required: true, help: 'Which tenant to change. Use one you created here, NOT "default".', example: '{{new_tenant_id}}' },
        {
          name: 'status',
          label: 'Status',
          in: 'body',
          kind: 'select',
          help: 'ACTIVE = keys work. SUSPENDED = every call by this tenant is refused with 403.',
          example: 'SUSPENDED',
          options: [
            { value: 'ACTIVE', label: 'ACTIVE' },
            { value: 'SUSPENDED', label: 'SUSPENDED' },
          ],
        },
        { name: 'timezone', label: 'Timezone', in: 'body', kind: 'text', help: TIMEZONE_HELP + ' Leave it empty to keep the current one.', example: 'Asia/Kolkata', placeholder: 'Asia/Dhaka' },
        { name: 'settings', label: 'Settings', in: 'body', kind: 'json', help: 'Replaces the tenant settings.', advanced: true },
      ],
    },
    {
      id: 'rotate-master-key',
      title: 'Rotate master key',
      method: 'POST',
      path: '/admin/tenants/{id}/rotate-master-key',
      summary: 'Issues a new master key for the tenant and returns it once. The old key stops working immediately.',
      details: 'Use it when a master key may have leaked. Anything still using the old key gets 401 `AUTH_INVALID_API_KEY`. API keys minted by the tenant are not affected.',
      credential: 'platform',
      successStatus: 200,
      destructive: true,
      tips: [DEFAULT_TENANT_WARNING, 'An unknown id is 404 TENANT_NOT_FOUND.'],
      fields: [
        { name: 'id', label: 'Tenant', in: 'path', kind: 'ref', ref: 'tenant', required: true, help: 'Whose key to rotate. Use one you created here, NOT "default".', example: '{{new_tenant_id}}' },
      ],
    },
    {
      id: 'verify-chain',
      title: 'Verify hash chain',
      method: 'GET',
      path: '/admin/verify-chain',
      summary: 'Re-computes each tenant\'s chain of transaction hashes and reports whether any record was altered or removed.',
      details:
        'Every transaction stores a hash of its contents plus the previous transaction\'s hash, so editing any old row breaks every link after it. The answer is `{verified, tenants: [{tenant_id, verified, last_seq, head_hash, broken_seq, broken_transaction_id, reason}]}`. A new tenant with no transactions has `last_seq: 0` and an all-zero head hash.',
      credential: 'platform',
      successStatus: 200,
      fields: [
        { name: 'tenant', label: 'Tenant', in: 'query', kind: 'ref', ref: 'tenant', help: 'Check only this tenant. Leave it empty to check every tenant, which is slower on big databases.', example: '{{tenant_id}}' },
      ],
    },
    {
      id: 'self-recon-run',
      title: 'Run the self-reconciliation now',
      method: 'POST',
      path: '/admin/self-recon/run',
      summary: 'Recomputes every balance of one tenant from its transactions and reports any balance whose stored amounts no longer match ("drift").',
      details:
        'Jblink runs this check by itself every day, by default at 00:30 in each tenant\'s own timezone (`ledger.self-recon.cron`, env `JBLINK_SELF_RECON_CRON`; set it to `0 * * * * *` to run every minute in a demo). This button runs it now. For each balance it adds up the APPLIED transactions (credit and debit) and the open holds (inflight), and compares the result with the stored `balance`, `credit_balance`, `debit_balance` and inflight amounts. A hot balance counts as its row plus its shards. The answer is `{run_id, tenant_id, trigger, clean, balances_checked, drifting_balances, drifts: [{balance_id, fields: {<column>: {stored, recomputed}}}]}`; amounts are minor units as strings. The same result is written to the event feed as `ledger.self_recon.completed` (clean) or `ledger.self_recon.drift`, and drift raises the metric `ledger.self_recon.drift`.',
      credential: 'platform',
      successStatus: 200,
      tips: [
        'With the platform key, `tenant` is required (400 GEN_VALIDATION_ERROR without it; 404 TENANT_NOT_FOUND for an unknown one).',
        'This is the one /admin route a tenant master key may call too: switch the credential to "Master key" and leave `tenant` empty to check your own tenant. API keys get 403 whatever their scopes.',
        'clean: false means a stored balance disagrees with its own transactions. That should never happen; treat it as an incident.',
      ],
      fields: [
        { name: 'tenant', label: 'Tenant', in: 'query', kind: 'ref', ref: 'tenant', help: 'The tenant to check. Required with the platform key; with a master key leave it empty (or give that key\'s own tenant).', example: '{{tenant_id}}' },
      ],
    },
    {
      id: 'start-export',
      title: 'Export to CSV (MinIO/S3)',
      method: 'POST',
      path: '/admin/exports',
      summary: 'Starts a background export of one tenant\'s transactions and/or balance snapshots, as CSV files in the MinIO bucket, and returns its export id at once (202).',
      details:
        'Auditors and finance teams use these files: one CSV per kind, written to `<prefix>/<tenant>/<export id>/<kind>.csv` in the bucket (MinIO console: http://localhost:9001, bucket `jblink-exports`). `from` and `to` are **business dates in the tenant\'s timezone**, both included: a transaction counts when it was created between `from` 00:00 and the end of `to` in that zone. Snapshots are the end-of-day ones of those dates plus any ad hoc ones taken then. The export streams, so a big range never needs more memory, only more time. Follow it with **Export status**.',
      credential: 'platform',
      successStatus: 202,
      tips: [
        'from after to, an unknown kind or a range over 366 days is 400 GEN_VALIDATION_ERROR.',
        'An unknown tenant is 404 TENANT_NOT_FOUND.',
        'Set JBLINK_EXPORT_AFTER_EOD=true and every passed end-of-day run exports its own day (trigger "EOD").',
      ],
      fields: [
        { name: 'tenant', label: 'Tenant', in: 'body', kind: 'ref', ref: 'tenant', required: true, help: 'Whose data to export. Each export covers exactly one tenant.', example: '{{tenant_id}}' },
        { name: 'from', label: 'From (date)', in: 'body', kind: 'text', required: true, help: 'First business date, YYYY-MM-DD, in the tenant\'s timezone.', example: '2026-12-01' },
        { name: 'to', label: 'To (date)', in: 'body', kind: 'text', required: true, help: 'Last business date, YYYY-MM-DD, included.', example: '2026-12-31' },
        { name: 'kinds', label: 'Kinds', in: 'body', kind: 'json', help: 'Which files: ["transactions", "balance_snapshots"]. Leave it empty for both.', example: ['transactions', 'balance_snapshots'], advanced: true },
      ],
    },
    {
      id: 'get-export',
      title: 'Export status',
      method: 'GET',
      path: '/admin/exports/{id}',
      summary: 'Shows an export\'s state (pending, running, done or failed), and once done the object key and row count of each CSV file.',
      details:
        'Poll this until `status` is `done` (or `failed`, with `error` saying why). `object_keys.transactions` is the file\'s key inside `bucket`; `row_counts` counts data rows, not the header line.',
      credential: 'platform',
      successStatus: 200,
      tips: ['An unknown id is 404 GEN_NOT_FOUND.'],
      fields: [
        { name: 'id', label: 'Export id', in: 'path', kind: 'text', required: true, help: 'The export_id (exp_…) from Export to CSV.', example: '{{export_id}}' },
      ],
    },
  ],
  browse: {
    path: '/admin/tenants?limit=50',
    credential: 'platform',
    columns: [
      { key: 'tenant_id', label: 'Id' },
      { key: 'name', label: 'Name' },
      { key: 'status', label: 'Status' },
      { key: 'timezone', label: 'Timezone' },
      { key: 'created_at', label: 'Created' },
    ],
    emptyText: 'No tenants visible. Check that the platform key is configured (LEDGER_SECURITY_PLATFORM_ADMIN_KEY).',
  },
};
