import type { FeatureSpec, FieldSpec } from './types';

/**
 * Balances: where money actually sits.
 * Source of truth: ledger-web/.../controller/BalanceController.java, BalanceHistoryController.java,
 * dto/request/CreateBalanceRequest.java, validation/CreateBalanceValidator.java; filterable fields from
 * FilterSchemas.BALANCES.
 */

const balanceField: FieldSpec = {
  name: 'id',
  label: 'Balance',
  in: 'path',
  kind: 'ref',
  ref: 'balance',
  required: true,
  help: 'The balance id (starts with bln_). Pick one you created or seeded.',
  example: '{{bal_alice}}',
};

export const balances: FeatureSpec = {
  slug: 'balances',
  title: 'Balances',
  group: 'Core ledger',
  icon: 'Wallet',
  tagline: 'Wallets that hold money in one currency.',
  intro: `A **balance** is a wallet that holds money in exactly one currency. It lives inside a ledger, and every transaction moves money from one balance to another. You never set the amount directly: it only changes when a transaction credits or debits it.

Each balance tracks several numbers. \`credit_balance\` is everything received, \`debit_balance\` is everything sent, and \`balance\` is credits minus debits. The \`inflight_*\` numbers are holds that are not yet committed. Amounts come back in **minor units**: with \`precision\` 100, a \`balance\` of 1050 means 10.50 USD.

Special system balances such as \`@World\` (money entering or leaving Jblink) are called **indicators**. They live in the general ledger (\`general_ledger_id\`) and you can refer to them by name instead of by id.

You can also ask what a balance was at any past moment (**history**), and take **snapshots** to make those questions fast.`,
  diagram: `Ledger "Customer wallets"
 ├─ Balance  Alice  USD  balance = credits − debits
 └─ Balance  Bob    USD
General ledger (general_ledger_id)
 └─ @World  USD   money from outside the system`,
  concepts: [
    'balance',
    'ledger',
    'general-ledger',
    'currency',
    'precision',
    'minor-units',
    'indicator',
    'world',
    'inflight',
    'queue',
    'balance-history',
    'snapshot',
    'hot-balance',
    'meta-data',
    'filter',
  ],
  folders: ['04', '10'],
  related: ['ledgers', 'transactions', 'monitors', 'metadata'],
  endpoints: [
    {
      id: 'create',
      title: 'Create a balance',
      method: 'POST',
      path: '/balances',
      summary: 'Creates an empty wallet (balance 0) in one ledger and currency, and returns its id (bln_…).',
      details:
        'A new balance always starts at zero. To put money in, send a transaction from `@World` to it on the **Transactions** page.',
      successStatus: 201,
      tips: [
        'Currency is upper-cased for you, so "usd" becomes "USD".',
        'Indicator is only allowed when the ledger is general_ledger_id, and must start with @ (e.g. @cash).',
        'Fund lineage is removed: sending track_fund_lineage or allocation_strategy answers 400 BAL_VALIDATION_ERROR.',
        'Identities are removed: sending identity_id answers 400 BAL_VALIDATION_ERROR. Keep customer details in your own product.',
        'An unknown ledger id answers 400 GEN_BAD_REQUEST.',
        'Hot with a shard_count other than 8, 16, 32 or 64 answers 400 BAL_VALIDATION_ERROR; a hot balance shows shard_count in the answer.',
      ],
      fields: [
        {
          name: 'ledger_id',
          label: 'Ledger',
          in: 'body',
          kind: 'ref',
          ref: 'ledger',
          required: true,
          help: 'Which ledger the balance belongs to. Use general_ledger_id for system balances with an indicator.',
          example: '{{ledger_id}}',
        },
        {
          name: 'currency',
          label: 'Currency',
          in: 'body',
          kind: 'text',
          required: true,
          help: 'The one currency this balance holds, e.g. USD, EUR or a made-up code like POINTS. It cannot hold any other currency.',
          example: 'USD',
        },
        {
          name: 'precision',
          label: 'Precision',
          in: 'body',
          kind: 'number',
          help: 'How many minor units make one major unit: 100 means amounts are stored in cents. A whole number. Leave empty and the first transaction decides.',
          example: 100,
        },
        {
          name: 'meta_data',
          label: 'Metadata',
          in: 'body',
          kind: 'json',
          help: 'Any extra JSON to keep with the balance, such as your own customer id. The console uses meta_data.owner to label balances in dropdowns. Do not put personal data (PII) here: your product owns PII.',
          example: { owner: 'alice {{run}}' },
        },
        {
          name: 'hot',
          label: 'Hot (sharded)',
          in: 'body',
          kind: 'json',
          help: 'Only for balances that many transactions hit at the same moment, such as a fee pool or a merchant. Send {"shard_count": 32} (8, 16, 32 or 64; {} also means 32) and the amounts are spread over that many hidden shards, so postings do not wait for each other. You still see one total; overdraft is checked on that total. Leave empty for a normal balance. The count cannot change later.',
          placeholder: '{"shard_count": 32}',
          advanced: true,
        },
        {
          name: 'indicator',
          label: 'Indicator',
          in: 'body',
          kind: 'text',
          help: 'A readable name like @cash that you can use instead of the id in transactions. Only for balances in general_ledger_id.',
          placeholder: '@cash_{{run}}',
          advanced: true,
        },
      ],
    },
    {
      id: 'get',
      title: 'Get a balance',
      method: 'GET',
      path: '/balances/{id}',
      summary: 'Fetches one balance with its current credit, debit, net and inflight amounts.',
      details:
        'Amounts are in minor units. Turn on **With queued** to also see `queued_debit_balance` and `queued_credit_balance`: money in transactions that are queued but not applied yet.',
      successStatus: 200,
      tips: ['An unknown id answers 404 BAL_NOT_FOUND.'],
      fields: [
        balanceField,
        {
          name: 'include',
          label: 'Include',
          in: 'query',
          kind: 'select',
          help: 'Embed the related ledger object in the answer, so you do not need a second call.',
          options: [{ value: 'ledger', label: 'ledger — embed the ledger' }],
          example: 'ledger',
        },
        {
          name: 'with_queued',
          label: 'With queued',
          in: 'query',
          kind: 'boolean',
          help: 'Also add the sums of queued transactions that have not reached this balance yet.',
          example: true,
        },
      ],
    },
    {
      id: 'get-by-indicator',
      title: 'Get a balance by indicator',
      method: 'GET',
      path: '/balances/indicator/{indicator}/currency/{currency}',
      summary: 'Looks up a system balance by its readable name (like @World) and currency instead of its id.',
      details: 'Indicators are unique per currency, so @cash in USD and @cash in EUR are two different balances.',
      successStatus: 200,
      tips: [
        'An indicator that does not exist in that currency answers 404 BAL_NOT_FOUND.',
        '@World is usually negative: every amount that enters the system from outside is debited from it.',
      ],
      fields: [
        {
          name: 'indicator',
          label: 'Indicator',
          in: 'path',
          kind: 'text',
          required: true,
          help: 'The name starting with @, e.g. @World or one you created with Create a balance.',
          example: '@World',
        },
        { name: 'currency', label: 'Currency', in: 'path', kind: 'text', required: true, help: 'Currency of the indicator balance, e.g. USD.', example: 'USD' },
      ],
    },
    {
      id: 'list',
      title: 'List balances',
      method: 'GET',
      path: '/balances',
      summary: 'Lists balances, newest first, 10 per page unless you set a limit.',
      details:
        'You can also filter with query parameters named `<field>_<operator>`, e.g. `ledger_id_eq=ldg_…`. For richer filters use **Filter balances**.',
      successStatus: 200,
      fields: [
        { name: 'limit', label: 'Limit', in: 'query', kind: 'number', help: 'How many rows to return (1–100).', default: 10, example: 10 },
        { name: 'offset', label: 'Offset', in: 'query', kind: 'number', help: 'How many rows to skip, for paging.', example: 0, advanced: true },
        {
          name: 'ledger_id_eq',
          label: 'In ledger',
          in: 'query',
          kind: 'ref',
          ref: 'ledger',
          help: 'Only balances inside this ledger.',
          example: '{{ledger_id}}',
          advanced: true,
        },
        { name: 'currency_eq', label: 'Currency is', in: 'query', kind: 'text', help: 'Only balances in this currency, e.g. USD.', advanced: true },
      ],
    },
    {
      id: 'filter',
      title: 'Filter balances',
      method: 'POST',
      path: '/balances/filter',
      summary: 'Searches balances with a list of filters, sorting and an optional total count.',
      details:
        'Amount fields such as `balance` compare as numbers in minor units, so `balance gt 10000` means "more than 100.00" at precision 100. With **Include total count** on, the answer is `{data, total_count}`.',
      successStatus: 200,
      tips: [
        'An unknown field is rejected with 400 GEN_VALIDATION_ERROR. Try it with "Send anyway".',
        'A limit above 100 is rejected with 400 GEN_VALIDATION_ERROR.',
      ],
      fields: [
        {
          name: 'filters',
          label: 'Filters',
          in: 'body',
          kind: 'filters',
          filterFields: [
            'balance_id',
            'ledger_id',
            'indicator',
            'currency',
            'balance',
            'credit_balance',
            'debit_balance',
            'inflight_balance',
            'inflight_credit_balance',
            'inflight_debit_balance',
            'created_at',
            'meta_data.owner',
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
        { name: 'sort_by', label: 'Sort by', in: 'body', kind: 'text', help: 'Field to sort on, e.g. created_at or balance.', example: 'created_at', advanced: true },
        {
          name: 'sort_order',
          label: 'Sort order',
          in: 'body',
          kind: 'select',
          help: 'asc = smallest or oldest first, desc = largest or newest first.',
          options: [
            { value: 'asc', label: 'asc' },
            { value: 'desc', label: 'desc' },
          ],
          example: 'asc',
          advanced: true,
        },
        { name: 'include_count', label: 'Include total count', in: 'body', kind: 'boolean', help: 'Also return how many rows match in total (slower on big tables).', example: true },
      ],
    },
    {
      id: 'at',
      title: 'Balance at a point in time',
      method: 'GET',
      path: '/balances/{id}/at',
      summary: 'Answers “what was this balance at that moment?” by replaying its transactions up to the timestamp.',
      details:
        'Returns `{balance: {balance, credit_balance, debit_balance, currency, balance_id}, timestamp, from_source}`. Backdated transactions count from their `effective_date`. Normally Jblink starts from the latest snapshot before the timestamp; **From source** makes it replay from zero instead.',
      successStatus: 200,
      tips: [
        'The timestamp must be RFC 3339 with a zone, e.g. 2030-01-01T00:00:00Z. Anything else answers 400 BAL_INVALID_TIMESTAMP.',
        'A timestamp before the balance existed simply returns zeros.',
      ],
      fields: [
        balanceField,
        {
          name: 'timestamp',
          label: 'At',
          in: 'query',
          kind: 'datetime',
          required: true,
          help: 'The moment you want to look back to, in RFC 3339 form with a time zone (Z = UTC).',
          example: '{{now}}',
        },
        {
          name: 'from_source',
          label: 'From source',
          in: 'query',
          kind: 'boolean',
          help: 'Ignore snapshots and recompute from every transaction. Slower, but useful to check that snapshots agree.',
          advanced: true,
        },
      ],
    },
    {
      id: 'snapshots',
      title: 'Take balance snapshots',
      method: 'POST',
      path: '/balances-snapshots',
      summary: 'Starts a background job that records the current amounts of every balance in your tenant.',
      details:
        'Snapshots make **Balance at a point in time** faster, because Jblink can start from a recent snapshot instead of replaying every transaction. The call returns at once with a message; the work continues in the background.',
      successStatus: 200,
      tips: ['A batch size of 0, a negative number or text is rejected with 400 GEN_VALIDATION_ERROR.'],
      fields: [
        {
          name: 'batch_size',
          label: 'Batch size',
          in: 'query',
          kind: 'number',
          help: 'How many balances to snapshot per database round. The default is fine for local testing.',
          example: 500,
        },
      ],
    },
  ],
  browse: {
    path: '/balances?limit=50',
    columns: [
      { key: 'balance_id', label: 'Id' },
      { key: 'indicator', label: 'Indicator' },
      { key: 'currency', label: 'Currency' },
      { key: 'balance', label: 'Balance (minor units)' },
      { key: 'inflight_balance', label: 'Inflight' },
      { key: 'ledger_id', label: 'Ledger' },
      { key: 'created_at', label: 'Created' },
    ],
    emptyText: 'No balances yet. Click "Seed demo data" in the top bar, or create one in the Try it tab.',
  },
};
