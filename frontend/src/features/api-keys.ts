import type { FeatureSpec } from './types';

/**
 * Source of truth: ledger-web/.../controller/ApiKeyController.java, dto/request/CreateApiKeyRequest.java,
 * ledger-service/.../domain/Scopes.java (resources, actions, wildcards) and
 * ledger-security/.../service/ScopeMatrix.java (which scope each route needs).
 */
const SCOPE_HELP =
  'Each scope is resource:action. Resources: ledgers, balances, accounts, identities, transactions, balance-monitors, hooks, api-keys, search, reconciliation, metadata, backup, or * (all). Actions: read (GET), write (POST/PUT/PATCH), delete (DELETE), or * (all). Example: ledgers:read, transactions:*, *:*.';

export const apiKeys: FeatureSpec = {
  slug: 'api-keys',
  title: 'API keys',
  group: 'Platform',
  icon: 'KeyRound',
  tagline: 'Scoped keys for apps — and testing permission errors.',
  intro: `Your tenant's **master key** can do everything, so you would not give it to a mobile app or a partner. Instead you mint an **API key** with a list of **scopes**, such as \`ledgers:read\` and \`transactions:write\`. The key is sent in the same \`X-Jblink-Key\` header as the master key. Jblink tells them apart because a master key starts with \`mk_<tenant>_\`.

A scope is \`resource:action\`. The action comes from the HTTP method: GET is \`read\`, POST/PUT/PATCH is \`write\`, and DELETE is \`delete\`. Read-only POSTs such as \`/ledgers/filter\` and \`/search/{collection}\` accept either \`read\` or \`write\`. \`*\` is a wildcard for either part. If a key lacks the scope a call needs, the answer is **403 \`AUTH_INSUFFICIENT_PERMISSIONS\`**. Hooks are special: they need the master key or \`hooks:*\`.

Every key has an **owner** (a free-text id such as a user or app name). With the master key you must pass \`owner\` when you create, list and revoke keys. The plaintext \`key\` is returned **once**, on create, so save it then. To try a 403, create a read-only key, then pick **"API key"** in the credential switcher. The console stores the seeded key automatically, so no copy-paste is needed.`,
  diagram: `X-Jblink-Key: <api key>   scopes = [ledgers:read, balances:read]
  GET  /ledgers        → needs ledgers:read   → 200
  POST /ledgers        → needs ledgers:write  → 403 AUTH_INSUFFICIENT_PERMISSIONS
  POST /ledgers/filter → read query           → 200
  GET  /hooks          → needs hooks:*        → 403 AUTH_MASTER_KEY_REQUIRED`,
  concepts: ['api-key', 'scope', 'master-key', 'tenant', 'error-envelope'],
  folders: ['14'],
  related: ['system', 'admin'],
  endpoints: [
    {
      id: 'create',
      title: 'Create an API key',
      method: 'POST',
      path: '/api-keys',
      summary: 'Mints a new scoped key and returns its id (api_key_…) plus the plaintext key, shown only this once.',
      details: 'The response has `key` (the secret to send in X-Jblink-Key), `api_key_id` (used to revoke it), `owner_id`, `scopes` and `expires_at`. Only a hash of the key is stored, so a lost key cannot be recovered. Revoke it and make a new one.',
      successStatus: 201,
      tips: [
        'After creating a key, choose "API key" in the credential switcher to send requests as it. The console uses the seeded key automatically. Calls outside its scopes answer 403.',
        'An API key can only mint keys if it has api-keys:write, and only with scopes it already holds. Asking for more is 403 AUTH_SCOPE_ESCALATION.',
        'An unknown scope such as nope:read is rejected with 400 APIKEY_INVALID.',
        'With the master key, leaving out owner is 400 APIKEY_OWNER_REQUIRED.',
      ],
      fields: [
        { name: 'name', label: 'Name', in: 'body', kind: 'text', required: true, help: 'A label so you can recognise the key later, e.g. "mobile app (read only)". Up to 255 characters.', example: 'seed-reader-{{run}}' },
        { name: 'owner', label: 'Owner', in: 'body', kind: 'text', required: true, help: 'Who the key belongs to: a user id, app name or team. Required with the master key. You will need the same owner to list or revoke it.', example: 'seed-user' },
        { name: 'scopes', label: 'Scopes', in: 'body', kind: 'tags', required: true, help: SCOPE_HELP, example: ['ledgers:read', 'balances:read'] },
        { name: 'expires_at', label: 'Expires at', in: 'body', kind: 'datetime', required: true, help: 'When the key stops working (RFC 3339, UTC). It must be in the future. After it passes, calls with the key answer 401 AUTH_EXPIRED_API_KEY.', example: '2030-01-01T00:00:00Z' },
      ],
    },
    {
      id: 'list',
      title: 'List API keys',
      method: 'GET',
      path: '/api-keys',
      summary: 'Lists the keys of one owner: names, scopes, expiry, last use and whether revoked. The secret is never returned.',
      successStatus: 200,
      tips: ['With the master key, owner is required. Without it you get 400 APIKEY_OWNER_REQUIRED.'],
      fields: [
        { name: 'owner', label: 'Owner', in: 'query', kind: 'text', required: true, help: 'Whose keys to list. The demo seed uses "seed-user".', example: 'seed-user' },
      ],
    },
    {
      id: 'revoke',
      title: 'Revoke an API key',
      method: 'DELETE',
      path: '/api-keys/{id}',
      summary: 'Permanently disables a key. Any call made with it afterwards answers 401 AUTH_INVALID_API_KEY.',
      details: 'Revoking is idempotent: revoking an already-revoked key is another 204. The row stays in the list with `is_revoked: true`.',
      successStatus: 204,
      destructive: true,
      tips: [
        'The owner must match the key\'s owner. A different owner answers 404 APIKEY_NOT_FOUND, so one owner cannot even tell another owner\'s keys exist.',
        'Revoking the seeded key breaks the "API key" credential until you re-seed.',
      ],
      fields: [
        { name: 'id', label: 'API key', in: 'path', kind: 'ref', ref: 'apikey', required: true, help: 'The key id (starts with api_key_), not the secret itself.', example: '{{api_key_id}}' },
        { name: 'owner', label: 'Owner', in: 'query', kind: 'text', required: true, help: 'The owner the key was created for. Required with the master key.', example: 'seed-user' },
      ],
    },
  ],
  browse: {
    path: '/api-keys?owner=seed-user',
    columns: [
      { key: 'api_key_id', label: 'Id' },
      { key: 'name', label: 'Name' },
      { key: 'scopes', label: 'Scopes' },
      { key: 'expires_at', label: 'Expires' },
      { key: 'is_revoked', label: 'Revoked' },
    ],
    emptyText: 'No keys for owner "seed-user" yet. Click "Seed demo data" in the top bar, or create one in the Try it tab.',
  },
};
