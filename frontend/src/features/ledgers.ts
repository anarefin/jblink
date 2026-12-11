import type { FeatureSpec } from './types';

/**
 * EXEMPLAR feature spec — other feature files follow this shape and tone.
 * Source of truth for fields: ledger-web/.../dto/request/CreateLedgerRequest.java,
 * UpdateLedgerRequest.java, FilterRequest.java and LedgerController.java.
 */
export const ledgers: FeatureSpec = {
  slug: 'ledgers',
  title: 'Ledgers',
  group: 'Core ledger',
  icon: 'Library',
  tagline: 'Books that group balances — the top of the hierarchy.',
  intro: `A **ledger** is a named container for balances, like a folder. You might have one ledger for "Customer wallets" and another for "Company revenue". Ledgers hold no money themselves; balances inside them do.

Every Jblink tenant also has a built-in ledger with the id \`general_ledger_id\`. System balances such as \`@World\` (money entering or leaving the system) live there.

Start here: create a ledger, then go to **Balances** and create a balance inside it.`,
  diagram: `Tenant
 └─ Ledger "Customer wallets"   (ldg_…)
     ├─ Balance  Alice  USD     (bln_…)
     └─ Balance  Bob    USD     (bln_…)`,
  concepts: ['tenant', 'ledger', 'balance', 'meta-data', 'filter'],
  folders: ['02'],
  related: ['balances', 'metadata'],
  endpoints: [
    {
      id: 'create',
      title: 'Create a ledger',
      method: 'POST',
      path: '/ledgers',
      summary: 'Creates a new, empty ledger and returns its id (ldg_…).',
      successStatus: 201,
      tips: ['Names do not have to be unique, but meaningful names make the data browser easier to read.'],
      fields: [
        {
          name: 'name',
          label: 'Name',
          in: 'body',
          kind: 'text',
          required: true,
          help: 'A human-readable name for the ledger.',
          example: 'Customer wallets {{run}}',
        },
        {
          name: 'meta_data',
          label: 'Metadata',
          in: 'body',
          kind: 'json',
          help: 'Any extra JSON you want to store with the ledger (tags, owner, environment). Not interpreted by Jblink.',
          example: { env: 'local', team: 'payments' },
        },
      ],
    },
    {
      id: 'get',
      title: 'Get a ledger',
      method: 'GET',
      path: '/ledgers/{id}',
      summary: 'Fetches one ledger by its id.',
      successStatus: 200,
      fields: [
        {
          name: 'id',
          label: 'Ledger',
          in: 'path',
          kind: 'ref',
          ref: 'ledger',
          required: true,
          help: 'The ledger id (starts with ldg_). Pick one you created or seeded.',
          example: '{{ledger_id}}',
        },
      ],
    },
    {
      id: 'update',
      title: 'Rename a ledger',
      method: 'PUT',
      path: '/ledgers/{id}',
      summary: 'Changes the name of an existing ledger.',
      successStatus: 200,
      fields: [
        { name: 'id', label: 'Ledger', in: 'path', kind: 'ref', ref: 'ledger', required: true, help: 'Which ledger to rename.', example: '{{ledger_id}}' },
        { name: 'name', label: 'New name', in: 'body', kind: 'text', required: true, help: 'The new name. Blank is rejected with 400.', example: 'Customer wallets (renamed)' },
      ],
    },
    {
      id: 'list',
      title: 'List ledgers',
      method: 'GET',
      path: '/ledgers',
      summary: 'Lists ledgers, newest first, with paging.',
      details:
        'You can also filter with query parameters named `<field>_<operator>`, e.g. `name_ilike=%wallet%`. For richer filters use **Filter ledgers**.',
      successStatus: 200,
      fields: [
        { name: 'limit', label: 'Limit', in: 'query', kind: 'number', help: 'How many rows to return (1–100).', default: 20, example: 10 },
        { name: 'offset', label: 'Offset', in: 'query', kind: 'number', help: 'How many rows to skip — for paging.', example: 0, advanced: true },
        { name: 'name_ilike', label: 'Name contains', in: 'query', kind: 'text', help: 'Case-insensitive match; use % as a wildcard.', example: '%wallet%', advanced: true },
      ],
    },
    {
      id: 'filter',
      title: 'Filter ledgers',
      method: 'POST',
      path: '/ledgers/filter',
      summary: 'Searches ledgers with a list of filters, sorting and an optional total count.',
      details: 'This body shape is shared by every `/filter` endpoint (balances, transactions, identities, accounts).',
      successStatus: 200,
      tips: ['An unknown field or operator is rejected with 400 GEN_VALIDATION_ERROR — try it with "Send anyway".'],
      fields: [
        {
          name: 'filters',
          label: 'Filters',
          in: 'body',
          kind: 'filters',
          filterFields: ['name', 'ledger_id', 'created_at', 'meta_data.env'],
          help: 'Every row is one condition: field, operator, value.',
          example: [{ field: 'name', operator: 'ilike', value: '%{{run}}%' }],
        },
        {
          name: 'logical_operator',
          label: 'Combine with',
          in: 'body',
          kind: 'select',
          help: 'and = all filters must match; or = any filter may match.',
          options: [
            { value: 'and', label: 'and — all must match' },
            { value: 'or', label: 'or — any may match' },
          ],
          advanced: true,
        },
        { name: 'limit', label: 'Limit', in: 'body', kind: 'number', help: 'Max rows (1–100).', example: 20 },
        { name: 'sort_by', label: 'Sort by', in: 'body', kind: 'text', help: 'Field to sort on, e.g. created_at.', example: 'created_at', advanced: true },
        {
          name: 'sort_order',
          label: 'Sort order',
          in: 'body',
          kind: 'select',
          help: 'asc = oldest first, desc = newest first.',
          options: [
            { value: 'asc', label: 'asc' },
            { value: 'desc', label: 'desc' },
          ],
          advanced: true,
        },
        { name: 'include_count', label: 'Include total count', in: 'body', kind: 'boolean', help: 'Also return how many rows match in total (slower on big tables).', example: true },
      ],
    },
  ],
  browse: {
    path: '/ledgers?limit=50',
    columns: [
      { key: 'ledger_id', label: 'Id' },
      { key: 'name', label: 'Name' },
      { key: 'created_at', label: 'Created' },
    ],
    emptyText: 'No ledgers yet. Click "Seed demo data" in the top bar, or create one in the Try it tab.',
  },
};
