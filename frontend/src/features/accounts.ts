import type { FeatureSpec, FieldSpec } from './types';

/**
 * Accounts: bank-style account numbers that point at a balance.
 * Source of truth: ledger-web/.../controller/AccountController.java, MockedAccountController.java,
 * dto/request/CreateAccountRequest.java, validation/CreateAccountValidator.java,
 * service/impl/AccountServiceImpl.java; filterable fields from FilterSchemas.ACCOUNTS.
 */

const bankFields: FieldSpec[] = [
  {
    name: 'number',
    label: 'Account number',
    in: 'body',
    kind: 'text',
    required: true,
    help: 'The account number people would pay into. Must be unique. Use **Generate a mock account number** to get a random one.',
    example: '9{{$unique}}',
  },
  {
    name: 'bank_name',
    label: 'Bank name',
    in: 'body',
    kind: 'text',
    required: true,
    help: 'Name of the bank that issues the number. Any text; the mock generator uses "Jblink Bank".',
    example: 'Jblink Bank',
  },
];

const nameField: FieldSpec = {
  name: 'name',
  label: 'Account name',
  in: 'body',
  kind: 'text',
  help: 'A display name, e.g. "Jane savings". Leave empty to use the identity’s name (first + last name, or organization name).',
  advanced: true,
};

const metaField: FieldSpec = {
  name: 'meta_data',
  label: 'Metadata',
  in: 'body',
  kind: 'json',
  help: 'Any extra JSON to keep with the account, such as its purpose. Not interpreted by Jblink.',
  example: { purpose: 'savings' },
  advanced: true,
};

export const accounts: FeatureSpec = {
  slug: 'accounts',
  title: 'Accounts',
  group: 'Core ledger',
  icon: 'Landmark',
  tagline: 'Bank-style account numbers linked to balances.',
  intro: `An **account** gives a balance a bank-style face: an account number, a bank name and an owner. Think of the IBAN or account number printed on a card. The money is still in the balance; the account is a label that points at it, so an outside system can say "pay into 1234567890" without knowing the balance id.

Every account links three things: one **balance**, its **ledger**, and the **identity** that owns it. You can create an account two ways. Give a \`balance_id\` to wrap a balance that already exists. Or give \`ledger_id\` + \`identity_id\` + \`currency\` and Jblink creates a new balance for you.

In the default local setup Jblink does not invent account numbers, so you must send \`number\` and \`bank_name\`. **Generate a mock account number** gives you a random one to use.`,
  diagram: `Account  "Jane Doe"  Jblink Bank 1234567890   (acc_…)
 ├─ balance_id   → Balance USD   (bln_…)
 ├─ ledger_id    → Ledger        (ldg_…)
 └─ identity_id  → Identity Jane (idt_…)`,
  concepts: ['account', 'balance', 'ledger', 'identity', 'currency', 'meta-data', 'filter', 'scope'],
  folders: ['12'],
  related: ['balances', 'identities', 'ledgers'],
  endpoints: [
    {
      id: 'mocked-account',
      title: 'Generate a mock account number',
      method: 'GET',
      path: '/mocked-account',
      summary: 'Returns a random 10-digit account number and the bank name "Jblink Bank" for testing. Nothing is saved.',
      details: 'Copy `account_number` into the **Account number** field of a create call. Each call gives a new number.',
      successStatus: 200,
      fields: [],
    },
    {
      id: 'create',
      title: 'Create an account (new balance)',
      method: 'POST',
      path: '/accounts',
      summary: 'Creates a new empty balance in the ledger and currency you choose, and an account that points at it.',
      details:
        'Use this when the owner has no balance yet. The answer includes the new `balance_id`. With no **Account name**, the account is named after the identity.',
      successStatus: 201,
      tips: [
        'Without number and bank_name the call answers 400 GEN_VALIDATION_ERROR, because account number auto-generation is off by default.',
        'Reusing an account number answers 409 ACC_DUPLICATE.',
        'An unknown identity answers 404 IDT_NOT_FOUND.',
        'With an API key, this also needs balances:write, because a balance is created.',
      ],
      fields: [
        {
          name: 'ledger_id',
          label: 'Ledger',
          in: 'body',
          kind: 'ref',
          ref: 'ledger',
          required: true,
          help: 'The ledger the new balance goes into.',
          example: '{{ledger_id}}',
        },
        {
          name: 'identity_id',
          label: 'Owner',
          in: 'body',
          kind: 'ref',
          ref: 'identity',
          required: true,
          help: 'The person or business who owns the account and its new balance.',
          example: '{{identity_id}}',
        },
        { name: 'currency', label: 'Currency', in: 'body', kind: 'text', required: true, help: 'Currency of the new balance, e.g. USD.', example: 'USD' },
        ...bankFields,
        nameField,
        metaField,
      ],
    },
    {
      id: 'create-from-balance',
      title: 'Create an account (existing balance)',
      method: 'POST',
      path: '/accounts',
      summary: 'Puts an account number on a balance you already have. No new balance is created.',
      details:
        'The ledger and currency come from the balance, so do not send them. If the balance already has an identity, that identity becomes the owner and the **Owner** you send is ignored.',
      successStatus: 201,
      tips: [
        'Sending ledger_id or currency together with balance_id is rejected with 400 GEN_VALIDATION_ERROR "… not both".',
        'Owner is only required when the balance has no identity yet.',
      ],
      fields: [
        {
          name: 'balance_id',
          label: 'Balance',
          in: 'body',
          kind: 'ref',
          ref: 'balance',
          required: true,
          help: 'The existing balance (bln_…) this account number should point at.',
          example: '{{bal_bob}}',
        },
        {
          name: 'identity_id',
          label: 'Owner',
          in: 'body',
          kind: 'ref',
          ref: 'identity',
          help: 'The owner, used only when the balance has no identity linked yet.',
          example: '{{identity_org_id}}',
        },
        { ...bankFields[0], example: '9{{run}}' },
        bankFields[1],
        { ...nameField, example: 'Bob operating', advanced: false },
        metaField,
      ],
    },
    {
      id: 'get',
      title: 'Get an account',
      method: 'GET',
      path: '/accounts/{id}',
      summary: 'Fetches one account, optionally with its balance, identity and ledger embedded.',
      details: 'Without **Include**, the `balance`, `identity` and `ledger` keys come back as null; only their ids are filled in.',
      successStatus: 200,
      tips: [
        'An unknown id answers 404 ACC_NOT_FOUND.',
        'With an API key, each embedded object needs its own read scope (balances:read, identities:read, ledgers:read).',
      ],
      fields: [
        {
          name: 'id',
          label: 'Account',
          in: 'path',
          kind: 'ref',
          ref: 'account',
          required: true,
          help: 'The account id (starts with acc_). Pick one you created or seeded.',
          example: '{{account_id}}',
        },
        {
          name: 'include',
          label: 'Include',
          in: 'query',
          kind: 'text',
          help: 'Comma-separated list of related objects to embed: balance, identity, ledger. Saves extra calls.',
          example: 'balance,identity,ledger',
        },
      ],
    },
    {
      id: 'list',
      title: 'List accounts',
      method: 'GET',
      path: '/accounts',
      summary: 'Lists accounts, newest first, 20 per page unless you set a limit.',
      details:
        'You can also filter with query parameters named `<field>_<operator>`, e.g. `identity_id_eq=idt_…`. For richer filters use **Filter accounts**.',
      successStatus: 200,
      fields: [
        { name: 'limit', label: 'Limit', in: 'query', kind: 'number', help: 'How many rows to return (1–100).', default: 20, example: 10 },
        { name: 'offset', label: 'Offset', in: 'query', kind: 'number', help: 'How many rows to skip, for paging.', example: 0, advanced: true },
        {
          name: 'identity_id_eq',
          label: 'Owned by',
          in: 'query',
          kind: 'ref',
          ref: 'identity',
          help: 'Only accounts owned by this identity.',
          advanced: true,
        },
      ],
    },
    {
      id: 'filter',
      title: 'Filter accounts',
      method: 'POST',
      path: '/accounts/filter',
      summary: 'Searches accounts with a list of filters, sorting and an optional total count.',
      details: 'Same body shape as every other `/filter` endpoint. With **Include total count** on, the answer is `{data, total_count}`.',
      successStatus: 200,
      tips: ['An unknown field is rejected with 400 GEN_VALIDATION_ERROR. Try it with "Send anyway".'],
      fields: [
        {
          name: 'filters',
          label: 'Filters',
          in: 'body',
          kind: 'filters',
          filterFields: [
            'account_id',
            'name',
            'number',
            'bank_name',
            'currency',
            'ledger_id',
            'identity_id',
            'balance_id',
            'created_at',
            'meta_data.purpose',
          ],
          help: 'Every row is one condition: field, operator, value.',
          example: [{ field: 'ledger_id', operator: 'eq', value: '{{ledger_id}}' }],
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
        { name: 'offset', label: 'Offset', in: 'body', kind: 'number', help: 'How many matching rows to skip, for paging.', advanced: true },
        { name: 'sort_by', label: 'Sort by', in: 'body', kind: 'text', help: 'Field to sort on, e.g. created_at or name.', example: 'created_at', advanced: true },
        {
          name: 'sort_order',
          label: 'Sort order',
          in: 'body',
          kind: 'select',
          help: 'asc = oldest (or A) first, desc = newest (or Z) first.',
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
    path: '/accounts?limit=50',
    columns: [
      { key: 'account_id', label: 'Id' },
      { key: 'name', label: 'Name' },
      { key: 'number', label: 'Number' },
      { key: 'bank_name', label: 'Bank' },
      { key: 'currency', label: 'Currency' },
      { key: 'balance_id', label: 'Balance' },
      { key: 'created_at', label: 'Created' },
    ],
    emptyText: 'No accounts yet. Click "Seed demo data" in the top bar, or create one in the Try it tab.',
  },
};
