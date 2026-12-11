import type { FeatureSpec } from './types';

/**
 * Source of truth: ledger-web/.../controller/AdminTenantController.java, AdminChainController.java,
 * BackupController.java, dto/request/CreateTenantRequest.java and UpdateTenantRequest.java.
 * Every route here is platform-admin only (SecurityConfiguration: /admin/**, /backup, /backup-s3).
 */
const DEFAULT_TENANT_WARNING =
  'Never do this to the tenant named "default". The console runs on its master key, so suspending or rotating it breaks every page until the database is reset.';

export const admin: FeatureSpec = {
  slug: 'admin',
  title: 'Platform admin',
  group: 'Platform',
  icon: 'ShieldCheck',
  tagline: 'Tenants, hash-chain verification and backups.',
  intro: `These are the operator's tools. They are not used by a tenant's app; they are used by whoever runs the Jblink installation. Each **tenant** is a fully isolated set of books with its own ledgers, balances, keys and hash chain. Here you create tenants, suspend them, rotate their master keys, prove their transaction history has not been tampered with, and take backups.

Every route needs the **platform key**, sent as \`X-Platform-Key\`. It is set by \`LEDGER_SECURITY_PLATFORM_ADMIN_KEY\` on the server, and the console sends it when the credential is "Platform key". A tenant master key or API key is refused with **403 \`AUTH_INSUFFICIENT_PERMISSIONS\`**, and a wrong platform key with **401 \`AUTH_INVALID_API_KEY\`**.

**Careful:** the console itself runs as the tenant named **"default"**. Create a fresh tenant here and practise suspend and rotate on that one. Never use them on "default".`,
  diagram: `X-Platform-Key ──► /admin/tenants             create · list · get · suspend · rotate key
                ├─► /admin/verify-chain        re-hash every tenant's transaction chain
                └─► /backup, /backup-s3        dump the database (disk / S3)`,
  concepts: ['platform-key', 'tenant', 'master-key', 'hash-chain', 'backup', 'error-envelope'],
  folders: ['18'],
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
      tips: ['A missing name is 400 GEN_VALIDATION_ERROR.'],
      fields: [
        { name: 'name', label: 'Name', in: 'body', kind: 'text', required: true, help: 'The tenant\'s display name, e.g. the customer company. Up to 255 characters.', example: 'Acme {{run}}' },
        { name: 'master_key', label: 'Master key secret', in: 'body', kind: 'text', help: 'Choose the secret part yourself. Leave it empty and a strong one is generated, which is usually what you want.', advanced: true },
        { name: 'webhook_url', label: 'Webhook URL', in: 'body', kind: 'text', help: 'Where Jblink sends this tenant\'s event notifications (transaction applied, balance monitor fired, …).', example: 'https://example.com/webhooks/ledger' },
        { name: 'webhook_secret', label: 'Webhook secret', in: 'body', kind: 'text', help: 'Used to sign webhook bodies so the receiver can check they came from Jblink. Never returned. The tenant only shows webhook_secret_set.', example: 'whsec_dev_only', advanced: true },
        { name: 'webhook_headers', label: 'Webhook headers', in: 'body', kind: 'json', help: 'Extra HTTP headers added to every webhook call, as {"Header": "value"}.', example: { 'X-Env': 'local' }, advanced: true },
        { name: 'settings', label: 'Settings', in: 'body', kind: 'json', help: 'Per-tenant settings, e.g. a request rate limit {"rate_limit": {"rps": 50, "burst": 100}}.', example: { rate_limit: { rps: 50, burst: 100 } }, advanced: true },
      ],
    },
    {
      id: 'list-tenants',
      title: 'List tenants',
      method: 'GET',
      path: '/admin/tenants',
      summary: 'Lists tenants with their status, webhook settings and creation time, with paging.',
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
      summary: 'Fetches one tenant. The master key and webhook secret are never shown.',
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
      summary: 'Changes a tenant\'s status (ACTIVE or SUSPENDED) or webhook settings. Fields you leave out stay as they are.',
      details:
        'A **SUSPENDED** tenant\'s keys stop working at once: every call answers 403 `TENANT_SUSPENDED`. Set it back to ACTIVE to undo. An empty `webhook_url` or `webhook_secret` clears it.',
      credential: 'platform',
      successStatus: 200,
      destructive: true,
      tips: [DEFAULT_TENANT_WARNING, 'Any status other than ACTIVE or SUSPENDED is 400 GEN_VALIDATION_ERROR.'],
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
        { name: 'webhook_url', label: 'Webhook URL', in: 'body', kind: 'text', help: 'New webhook URL. An empty string clears it.', advanced: true },
        { name: 'webhook_secret', label: 'Webhook secret', in: 'body', kind: 'text', help: 'New signing secret. An empty string clears it.', advanced: true },
        { name: 'webhook_headers', label: 'Webhook headers', in: 'body', kind: 'json', help: 'Replaces the extra webhook headers.', advanced: true },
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
      id: 'backup',
      title: 'Back up to disk',
      method: 'GET',
      path: '/backup',
      summary: 'Dumps the database to the server\'s backup directory and answers "backup successful".',
      details: 'The backup path is on the ledger container, not your machine. Tenant keys, even master keys, are refused with 403.',
      credential: 'platform',
      successStatus: 200,
      fields: [],
    },
    {
      id: 'backup-s3',
      title: 'Back up to S3',
      method: 'GET',
      path: '/backup-s3',
      summary: 'Dumps the database and uploads it to the configured S3 bucket (MinIO in the local docker-compose).',
      details: 'Needs the S3 settings on the server. Locally, MinIO from docker-compose is used, and you can browse the bucket in its web console.',
      credential: 'platform',
      successStatus: 200,
      fields: [],
    },
  ],
  browse: {
    path: '/admin/tenants?limit=50',
    credential: 'platform',
    columns: [
      { key: 'tenant_id', label: 'Id' },
      { key: 'name', label: 'Name' },
      { key: 'status', label: 'Status' },
      { key: 'created_at', label: 'Created' },
    ],
    emptyText: 'No tenants visible. Check that the platform key is configured (LEDGER_SECURITY_PLATFORM_ADMIN_KEY).',
  },
};
