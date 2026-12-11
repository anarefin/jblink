import type { Tutorial } from './types';
import { errCode, json, short } from './helpers';
import { useConsole } from '@/lib/store';

export const apiKeysScopes: Tutorial = {
  slug: 'api-keys-scopes',
  title: 'API keys and scopes: least privilege',
  summary:
    'Mint a read-only key, prove it can read but not write, see that scopes are per resource, then revoke it and watch it stop working.',
  minutes: 5,
  level: 'Beginner',
  concepts: ['api-key', 'scope', 'master-key', 'tenant'],
  related: [
    { href: '/api-keys', label: 'API keys' },
    { href: '/ledgers', label: 'Ledgers' },
    { href: '/settings', label: 'Settings (credentials)' },
  ],
  steps: [
    {
      title: 'Create a ledger with the master key',
      explain: `So far every call has used your tenant's **master key**, which can do anything. Real services should get a key that can do only what they need. That is the principle of **least privilege**.

First, the master key creates a ledger for our new key to read.`,
      concepts: ['master-key', 'ledger'],
      request: { method: 'POST', path: '/ledgers', credential: 'master', body: json({ name: 'Keys tutorial {{run}}' }) },
      expectStatus: [201],
      capture: { tut_ledger: 'ledger_id' },
      takeaway: (b) => `Ledger "${b.name}" created (${short(b.ledger_id)}) with the master key.`,
    },
    {
      title: 'Create a read-only API key',
      explain: `An **API key** carries a list of **scopes**, the things it is allowed to do. Scopes look like \`<resource>:<action>\`. We grant just one, \`ledgers:read\`.

\`owner\` says who the key belongs to, and \`expires_at\` is when it stops working.`,
      concepts: ['api-key', 'scope'],
      request: {
        method: 'POST',
        path: '/api-keys',
        credential: 'master',
        body: json({
          name: 'tutorial-reader-{{run}}',
          owner: 'tutorial-{{run}}',
          scopes: ['ledgers:read'],
          expires_at: '2030-01-01T00:00:00Z',
        }),
      },
      expectStatus: [201],
      capture: { tut_key_id: 'api_key_id' },
      onResult: (b) => {
        if (typeof b?.key === 'string') useConsole.getState().setApiKey(b.key, 'tutorial reader');
      },
      takeaway: (b) =>
        `Key ${short(b.api_key_id)} created with scopes [${(b.scopes ?? []).join(', ')}]. The "key" field holds the secret, and this is the **only** time Jblink shows it. It stores only a hash. The console has saved it as your "API key" credential (labelled "tutorial reader"), so the next steps can sign with it.`,
    },
    {
      title: 'Read the ledger with the key (allowed)',
      explain: `Now the request is signed with the **API key** instead of the master key. Look at the credential in the preview. Reading a ledger needs \`ledgers:read\`, which our key has.`,
      concepts: ['scope'],
      request: { method: 'GET', path: '/ledgers/{{tut_ledger}}', credential: 'apikey' },
      expectStatus: [200],
      hint: 'A 401 usually means the console has no API key stored. Re-run "Create a read-only API key".',
      takeaway: (b) => `200 OK: the key read ledger "${b.name}". Reading is inside its scope.`,
    },
    {
      title: 'Create a ledger with the key (refused)',
      explain: `The same key tries to **create** a ledger. That needs \`ledgers:write\`, which we didn't grant. **We expect 403 Forbidden.**

401 and 403 are different answers. 401 means "I don't know who you are". 403 means "I know who you are, but you aren't allowed to do this".`,
      concepts: ['scope'],
      request: { method: 'POST', path: '/ledgers', credential: 'apikey', body: json({ name: 'Should not exist {{run}}' }) },
      expectStatus: [403],
      hint: 'We expected 403 AUTH_INSUFFICIENT_PERMISSIONS. A 401 means no API key is stored in the console.',
      takeaway: (b) =>
        `Refused with ${errCode(b) ?? '403'}: "${b?.error_detail?.message ?? ''}". The message names the missing scope, so a 403 is easy to debug.`,
    },
    {
      title: 'Read a balance with the key (refused)',
      explain: `Scopes are **per resource**. \`ledgers:read\` doesn't let the key read balances, even though balances live inside ledgers. **We expect 403 again.**`,
      concepts: ['scope'],
      request: { method: 'GET', path: '/balances?limit=1', credential: 'apikey' },
      expectStatus: [403],
      hint: 'We expected 403 for balances:read.',
      takeaway: (b) =>
        `Refused with ${errCode(b) ?? '403'}: "${b?.error_detail?.message ?? ''}". To let a service read wallets, you would add balances:read to its key.`,
    },
    {
      title: 'Revoke the key',
      explain: `The key has leaked or the service has been retired, so we switch the key off. Revoking needs the master key and the key's \`owner\`.`,
      concepts: ['api-key'],
      request: { method: 'DELETE', path: '/api-keys/{{tut_key_id}}?owner=tutorial-{{run}}', credential: 'master' },
      expectStatus: [204],
      takeaway: () => `204 No Content: the key is revoked. Success with nothing to return. Revoking takes effect immediately.`,
    },
    {
      title: 'Use the revoked key (refused)',
      explain: `The exact read that worked a minute ago, sent with the same key. It is revoked now, so Jblink no longer recognises it. **We expect 401 Unauthorized** (not 403).`,
      concepts: ['api-key'],
      request: { method: 'GET', path: '/ledgers/{{tut_ledger}}', credential: 'apikey' },
      expectStatus: [401],
      hint: 'We expected 401 AUTH_INVALID_API_KEY after revoking.',
      onResult: () => useConsole.getState().setApiKey(undefined),
      takeaway: (b) =>
        `Refused with ${errCode(b) ?? '401'}. A revoked key behaves exactly like a wrong one. We have also removed it from the console's stored credentials so it doesn't confuse you later.`,
    },
  ],
};
