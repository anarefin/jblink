import type { FeatureSpec, FieldSpec } from './types';

/**
 * Source of truth: ledger-web/.../controller/HooksController.java, dto/request/HookRequest.java,
 * ledger-service/.../domain/HookRules.java (validation and defaults) and
 * ledger-service/.../impl/QueuedPreTransactionHooks.java (pre hooks never block).
 */
const HOOK_FIELDS = (example: { url: string; type: string; timeout: number; retry: number }): FieldSpec[] => [
  { name: 'name', label: 'Name', in: 'body', kind: 'text', required: true, help: 'A label for the hook, e.g. "fraud-check".', example: 'fraud-check-{{run}}' },
  {
    name: 'url',
    label: 'URL',
    in: 'body',
    kind: 'text',
    required: true,
    help: 'Where Jblink POSTs the transaction. It must be an absolute http:// or https:// URL. A relative path is 400 HOOK_INVALID.',
    example: example.url,
  },
  {
    name: 'type',
    label: 'When',
    in: 'body',
    kind: 'select',
    required: true,
    help: 'PRE_TRANSACTION fires as a transaction starts to execute. POST_TRANSACTION fires after it has been applied.',
    example: example.type,
    options: [
      { value: 'PRE_TRANSACTION', label: 'PRE_TRANSACTION — before it is applied' },
      { value: 'POST_TRANSACTION', label: 'POST_TRANSACTION — after it is applied' },
    ],
  },
  {
    name: 'active',
    label: 'Active',
    in: 'body',
    kind: 'boolean',
    help: 'Whether the hook fires. Defaults to true when left out. Keep it false while testing so example.com is not called on every transaction.',
    example: false,
    default: false,
  },
  { name: 'timeout', label: 'Timeout (seconds)', in: 'body', kind: 'number', help: 'How long to wait for your service, 1–60 seconds. 0 or empty means the default of 30.', example: example.timeout, advanced: true },
  { name: 'retry_count', label: 'Retries', in: 'body', kind: 'number', help: 'How many times a failed call is retried, 0–10. The default is 3.', example: example.retry, advanced: true },
];

export const hooks: FeatureSpec = {
  slug: 'hooks',
  title: 'Hooks',
  group: 'Operations',
  icon: 'Webhook',
  tagline: 'Call your service before/after transactions.',
  intro: `A **hook** tells Jblink to POST each transaction to a URL you own. A \`PRE_TRANSACTION\` hook fires as a transaction starts executing, which is useful for logging or fraud scoring. A \`POST_TRANSACTION\` hook fires after the money has moved, which is useful for notifications or syncing another system.

Hooks are **fire-and-forget**. Jblink queues the call and carries on, so a slow, failing or "no" answer from your service never blocks, delays or changes the transaction. Failed calls are retried up to \`retry_count\` times.

Managing hooks needs the **master key** or an API key with \`hooks:*\`. Any other API key gets 403 \`AUTH_MASTER_KEY_REQUIRED\`. Unlike most pages, hook errors use the **bare** error envelope, with \`code\`, \`message\` and \`details\` at the top level beside \`error_detail\`.`,
  diagram: `POST /transactions
   ├─► PRE_TRANSACTION hooks  (queued, never block)
   ├─► balances updated
   └─► POST_TRANSACTION hooks (queued) ──► https://your-service/hook`,
  concepts: ['hook', 'transaction', 'master-key', 'scope', 'error-envelope'],
  folders: ['15'],
  related: ['transactions', 'api-keys'],
  endpoints: [
    {
      id: 'create',
      title: 'Create a hook',
      method: 'POST',
      path: '/hooks',
      summary: 'Registers a URL to call before or after every transaction and returns its id (hook_…).',
      successStatus: 201,
      tips: [
        'active defaults to TRUE. Send active: false unless you really want example.com called on every transaction.',
        'A missing name, a non-http URL or an unknown type is 400 HOOK_INVALID in the bare envelope.',
      ],
      fields: HOOK_FIELDS({ url: 'https://example.com/hooks/pre', type: 'PRE_TRANSACTION', timeout: 10, retry: 3 }),
    },
    {
      id: 'get',
      title: 'Get a hook',
      method: 'GET',
      path: '/hooks/{id}',
      summary: 'Fetches one hook, including when it last ran (last_run) and last succeeded (last_success).',
      successStatus: 200,
      fields: [
        { name: 'id', label: 'Hook', in: 'path', kind: 'ref', ref: 'hook', required: true, help: 'The hook id (starts with hook_).', example: '{{hook_id}}' },
      ],
    },
    {
      id: 'update',
      title: 'Update a hook',
      method: 'PUT',
      path: '/hooks/{id}',
      summary: 'Replaces a hook\'s settings: name, URL, type, active flag, timeout and retries.',
      details: 'This is a full replacement, not a patch. Send every field, because a missing name or URL is rejected with 400 HOOK_INVALID, and a missing active flag resets to true.',
      successStatus: 200,
      tips: ['An unknown id is 404 HOOK_NOT_FOUND.'],
      fields: [
        { name: 'id', label: 'Hook', in: 'path', kind: 'ref', ref: 'hook', required: true, help: 'Which hook to update.', example: '{{hook_id}}' },
        ...HOOK_FIELDS({ url: 'https://example.com/hooks/post', type: 'POST_TRANSACTION', timeout: 15, retry: 2 }),
      ],
    },
    {
      id: 'list',
      title: 'List hooks',
      method: 'GET',
      path: '/hooks',
      summary: 'Lists every hook in the tenant, optionally only one type.',
      successStatus: 200,
      fields: [
        {
          name: 'type',
          label: 'Type',
          in: 'query',
          kind: 'select',
          help: 'Only show hooks of this type. An unknown value is 400 HOOK_INVALID.',
          example: 'POST_TRANSACTION',
          options: [
            { value: 'PRE_TRANSACTION', label: 'PRE_TRANSACTION' },
            { value: 'POST_TRANSACTION', label: 'POST_TRANSACTION' },
          ],
        },
      ],
    },
    {
      id: 'delete',
      title: 'Delete a hook',
      method: 'DELETE',
      path: '/hooks/{id}',
      summary: 'Removes a hook so it no longer fires. Answers {"message": "hook deleted successfully"}.',
      successStatus: 200,
      destructive: true,
      tips: ['Deleting the same hook again is 404 HOOK_NOT_FOUND.'],
      fields: [
        { name: 'id', label: 'Hook', in: 'path', kind: 'ref', ref: 'hook', required: true, help: 'Which hook to delete. Only delete hooks you created.', example: '{{hook_id}}' },
      ],
    },
  ],
  browse: {
    path: '/hooks',
    columns: [
      { key: 'id', label: 'Id' },
      { key: 'name', label: 'Name' },
      { key: 'type', label: 'Type' },
      { key: 'active', label: 'Active' },
      { key: 'url', label: 'URL' },
    ],
    emptyText: 'No hooks yet. Create one (inactive) in the Try it tab.',
  },
};
