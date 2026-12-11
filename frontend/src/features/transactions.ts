import type { FeatureSpec, FieldSpec } from './types';

/**
 * Source of truth for fields: ledger-web/.../dto/request/RecordTransactionRequest.java,
 * DistributionRequest.java, FilterRequest.java, TransactionController.java,
 * TransactionQueryController.java, TransactionRecoveryController.java and LineageController.java.
 */

/** Filterable transaction fields (ledger-persistence FilterSchemas.TRANSACTIONS). */
export const TRANSACTION_FILTER_FIELDS = [
  'transaction_id',
  'parent_transaction',
  'reference',
  'status',
  'balance_id',
  'source',
  'destination',
  'indicator',
  'amount',
  'currency',
  'precision',
  'description',
  'created_at',
  'effective_date',
  'meta_data.channel',
];

/**
 * The POST /transactions body, shared with the Holds page. `examples` overrides the example of
 * individual fields; pass `undefined` to drop an example so "Fill example" leaves the field empty.
 */
export function recordTransactionFields(opts: {
  examples?: Record<string, FieldSpec['example'] | undefined>;
  defaults?: Record<string, FieldSpec['default']>;
  /** Fields to leave out entirely (e.g. "destination" on a split). */
  omit?: string[];
  /** Fields to show in the main form instead of under "More options". */
  promote?: string[];
} = {}): FieldSpec[] {
  const base: FieldSpec[] = [
    {
      name: 'amount',
      label: 'Amount',
      in: 'body',
      kind: 'number',
      help: 'How much to move, in normal units (10.5 means ten dollars fifty). Send either this or precise_amount, never both.',
      example: 100,
    },
    {
      name: 'precision',
      label: 'Precision',
      in: 'body',
      kind: 'number',
      help: 'How many minor units make one unit: 100 for cents. Jblink stores amount × precision as a whole number (10.5 × 100 = 1050). Must match the precision of the balances, or the call is refused.',
      example: 100,
      default: 100,
    },
    {
      name: 'currency',
      label: 'Currency',
      in: 'body',
      kind: 'text',
      required: true,
      help: 'ISO code such as USD. Must match the currency of both balances.',
      example: 'USD',
    },
    {
      name: 'reference',
      label: 'Reference',
      in: 'body',
      kind: 'text',
      required: true,
      help: 'Your unique id for this movement, and the idempotency key: sending the same body again with the same reference returns the stored row instead of moving money twice.',
      example: 'ui-transfer-{{run}}',
    },
    {
      name: 'description',
      label: 'Description',
      in: 'body',
      kind: 'text',
      required: true,
      help: 'A short human note. Required: a blank description is rejected with 400.',
      example: 'Alice pays Bob',
    },
    {
      name: 'source',
      label: 'Source (money leaves)',
      in: 'body',
      kind: 'ref',
      ref: 'balance',
      allowIndicator: true,
      help: 'The balance that is debited. Pick a balance, or an indicator such as @World (money coming in from outside). Use either source or sources.',
      example: '{{bal_alice}}',
    },
    {
      name: 'destination',
      label: 'Destination (money arrives)',
      in: 'body',
      kind: 'ref',
      ref: 'balance',
      allowIndicator: true,
      help: 'The balance that is credited. An indicator such as @cash is created in the general ledger on first use. Use either destination or destinations.',
      example: '{{bal_bob}}',
    },
    {
      name: 'skip_queue',
      label: 'Apply now (skip_queue)',
      in: 'body',
      kind: 'boolean',
      help: 'On: applied synchronously, the response says APPLIED (or fails right away). Off (default): the row is QUEUED and the background worker applies it a moment later.',
    },
    {
      name: 'allow_overdraft',
      label: 'Allow overdraft',
      in: 'body',
      kind: 'boolean',
      help: 'Let the source go below zero. Needed when the source is @World, which is always negative. Without it a source without enough money fails with TXN_INSUFFICIENT_FUNDS.',
    },
    {
      name: 'dry_run',
      label: 'Dry run (preview only)',
      in: 'body',
      kind: 'boolean',
      help: 'Validate and show the resulting balances, but write, lock and queue nothing. Answers 200 with would_apply and a before/after per balance.',
    },
    {
      name: 'meta_data',
      label: 'Metadata',
      in: 'body',
      kind: 'json',
      help: 'Any JSON you want stored with the transaction (order id, channel). You can filter on it later as meta_data.<key>.',
      example: { channel: 'console' },
    },
    {
      name: 'precise_amount',
      label: 'Precise amount (minor units)',
      in: 'body',
      kind: 'number',
      help: 'The amount already in minor units, as a whole number: 1050 with precision 100 is 10.50. Use instead of amount to avoid any rounding.',
      advanced: true,
    },
    {
      name: 'overdraft_limit',
      label: 'Overdraft limit',
      in: 'body',
      kind: 'number',
      help: 'With allow_overdraft on: how far below zero the source may go, in minor units. 0 or empty means no limit.',
      advanced: true,
    },
    {
      name: 'inflight',
      label: 'Hold (inflight)',
      in: 'body',
      kind: 'boolean',
      help: 'Reserve the money instead of moving it. You commit or void the hold later — see the Holds page.',
      advanced: true,
    },
    {
      name: 'atomic',
      label: 'Atomic',
      in: 'body',
      kind: 'boolean',
      help: 'Stored with the row. It matters for bulk batches, where it means all-or-nothing; see Bulk & refunds.',
      advanced: true,
    },
    {
      name: 'scheduled_for',
      label: 'Scheduled for',
      in: 'body',
      kind: 'datetime',
      help: 'A future RFC 3339 time. The row is stored as SCHEDULED and only moves money at that time.',
      advanced: true,
    },
    {
      name: 'effective_date',
      label: 'Effective date',
      in: 'body',
      kind: 'datetime',
      help: 'The accounting date, if it differs from when you record it (e.g. back-dating yesterday’s sale). Money still moves now; balance history uses this date.',
      advanced: true,
    },
    {
      name: 'inflight_expiry_date',
      label: 'Hold expires at',
      in: 'body',
      kind: 'datetime',
      help: 'Holds only: when this time passes, whatever is still held is voided automatically and returns to the source.',
      advanced: true,
    },
    {
      name: 'inflight_commit_date',
      label: 'Hold auto-commits at',
      in: 'body',
      kind: 'datetime',
      help: 'Holds only: when this time passes, whatever is still held is committed automatically.',
      advanced: true,
    },
    {
      name: 'sources',
      label: 'Sources (split)',
      in: 'body',
      kind: 'json',
      help: 'Several payers instead of one source: [{ identifier, distribution }]. distribution is "25%", a fixed amount like "10", or "left" (whatever remains); precise_distribution takes minor units.',
      advanced: true,
    },
    {
      name: 'destinations',
      label: 'Destinations (split)',
      in: 'body',
      kind: 'json',
      help: 'Several receivers instead of one destination: [{ identifier, distribution }]. Exactly one entry may say "left"; the shares must add up to the amount.',
      advanced: true,
    },
  ];
  const examples = opts.examples ?? {};
  const defaults = opts.defaults ?? {};
  return base
    .filter((f) => !opts.omit?.includes(f.name))
    .map((f) => {
      const out: FieldSpec = { ...f };
      if (f.name in examples) {
        if (examples[f.name] === undefined) delete out.example;
        else out.example = examples[f.name];
      }
      if (f.name in defaults) out.default = defaults[f.name];
      if (opts.promote?.includes(f.name)) out.advanced = false;
      return out;
    });
}

const FRESH_REFERENCE_TIP =
  'Every new movement needs a fresh reference. "Fill example" adds the run suffix ({{run}}); to send again, change the reference (e.g. add -2), otherwise you get a replay (same reference, same body) or 409 TXN_IDEMPOTENCY_MISMATCH (same reference, different body).';

export const transactions: FeatureSpec = {
  slug: 'transactions',
  title: 'Transactions',
  group: 'Money movement',
  icon: 'ArrowLeftRight',
  tagline: 'Move money between balances — every movement is one transaction.',
  intro: `A **transaction** moves an amount from a **source** balance to a **destination** balance. Jblink never edits a balance directly: the only way money changes is a transaction, and every transaction is kept forever. To undo one you record a **refund**, a new transaction going the other way.

Amounts are stored as whole numbers in **minor units**. You send \`amount: 10.5\` with \`precision: 100\` and Jblink stores \`precise_amount: 1050\` (cents). Or send \`precise_amount: 1050\` yourself. The precision and currency must match the balances.

Money has to come from somewhere. \`@World\` is a built-in **indicator** balance standing for "outside the system": funding Alice means \`@World → Alice\` with \`allow_overdraft: true\`, because @World goes negative as money enters. Other indicators such as \`@cash\` or \`@fees\` are created in the general ledger the first time you use them.

The **reference** is your idempotency key. Send the same body again and you get the stored row back with status 200 and the header \`Idempotent-Replayed: true\`. Nothing moves twice. By default a transaction is **QUEUED** and a worker applies it a moment later. With \`skip_queue: true\` it is applied before the response comes back.`,
  diagram: `  @World ──(fund, allow_overdraft)──▶ Alice ──(transfer)──▶ Bob
   (−1000)                           (+1000 −100)         (+100)

 POST /transactions  ─┬─ skip_queue: true  → 201 status APPLIED
                      ├─ (default)         → 201 status QUEUED
                      │                       worker applies copy "<reference>_q"
                      ├─ scheduled_for     → SCHEDULED until that time
                      ├─ inflight: true    → INFLIGHT (a hold, see Holds)
                      └─ dry_run: true     → 200 preview, nothing written`,
  concepts: [
    'transaction',
    'amount',
    'precise-amount',
    'precision',
    'minor-units',
    'reference',
    'idempotency',
    'world',
    'indicator',
    'overdraft',
    'skip-queue',
    'queue',
    'dry-run',
    'distribution',
    'scheduled',
    'effective-date',
    'lineage',
    'filter',
    'pagination',
    'error-envelope',
  ],
  folders: ['05', '06'],
  related: ['balances', 'holds', 'bulk-refunds', 'search'],
  endpoints: [
    {
      id: 'fund',
      title: 'Fund a balance from @World',
      method: 'POST',
      path: '/transactions',
      summary: 'Brings new money into the ledger: moves an amount from @World into a balance and applies it right away.',
      details:
        'This is the same endpoint as **Move money**, pre-set for the most common first step. `@World` stands for the outside world, so it needs `allow_overdraft: true` — it simply goes negative by what you bring in. Send it twice unchanged to see the idempotent replay: status 200 and the header `Idempotent-Replayed: true`.',
      successStatus: 201,
      tips: [
        FRESH_REFERENCE_TIP,
        'Without allow_overdraft, funding from @World fails with 400 TXN_INSUFFICIENT_FUNDS.',
      ],
      fields: recordTransactionFields({
        examples: {
          amount: 1000,
          reference: 'ui-fund-{{run}}',
          description: 'Initial funding',
          source: '@World',
          destination: '{{bal_alice}}',
          meta_data: { channel: 'console' },
        },
        defaults: { skip_queue: true, allow_overdraft: true },
        promote: ['allow_overdraft'],
      }),
    },
    {
      id: 'create',
      title: 'Move money',
      method: 'POST',
      path: '/transactions',
      summary: 'Records a transaction from one balance to another: queued by default, applied immediately with skip_queue.',
      details:
        'A **201** means the row was stored. Read its `status`: `APPLIED` (money moved), `QUEUED` (the worker will apply it; the worker writes the applied copy under the reference `<reference>_q`, so check that with **Get by reference**), `SCHEDULED` (waiting for `scheduled_for`) or `INFLIGHT` (a hold). A **200** with `Idempotent-Replayed: true` means you resent an earlier request and got the stored row back. With `dry_run: true` the 200 is a preview: `would_apply`, any `rejection`, and each balance before and after.',
      successStatus: 201,
      tips: [
        FRESH_REFERENCE_TIP,
        'Send either amount or precise_amount — both at once is 400 TXN_INVALID_AMOUNT.',
        'A source without enough money fails with 400 TXN_INSUFFICIENT_FUNDS when applied now; a queued row fails later in the worker instead.',
        'Precision 1 (or none) against a precision-100 balance is refused with a precision mismatch — always send the balance’s precision.',
      ],
      fields: recordTransactionFields(),
    },
    {
      id: 'split',
      title: 'Split a payment',
      method: 'POST',
      path: '/transactions',
      summary: 'One amount paid out to several destinations (or taken from several sources) in a single request.',
      details:
        'Replace `destination` with a `destinations` list (or `source` with `sources`). Each entry has an `identifier` (balance id or indicator) and a `distribution`:\n\n- `"60%"` — a percentage of the amount\n- `"10"` — a fixed amount in normal units (or `precise_distribution: "1000"` in minor units)\n- `"left"` — whatever remains after the others; at most one entry\n\nJblink records the parent row plus one leg per entry; the response lists each leg’s `transaction_id`.',
      successStatus: 201,
      tips: [
        FRESH_REFERENCE_TIP,
        'Send source or sources, not both (400 "either source or sources is required, not both").',
        'Shares that do not add up to the amount, or a second "left", are rejected with 400 TXN_INVALID_DISTRIBUTION.',
        'At most 100 entries per side.',
      ],
      fields: recordTransactionFields({
        omit: ['destination'],
        examples: {
          reference: 'ui-split-{{run}}',
          description: 'Split payout',
          destinations: [
            { identifier: '{{bal_bob}}', distribution: '60%' },
            { identifier: '@fees', distribution: '10' },
            { identifier: '@cash', distribution: 'left' },
          ],
        },
        defaults: { skip_queue: true },
        promote: ['destinations'],
      }),
    },
    {
      id: 'get',
      title: 'Get a transaction',
      method: 'GET',
      path: '/transactions/{id}',
      summary: 'Fetches one transaction by its id (txn_…), including its status and hash.',
      successStatus: 200,
      tips: ['An unknown id is 404 TXN_NOT_FOUND.'],
      fields: [
        {
          name: 'id',
          label: 'Transaction',
          in: 'path',
          kind: 'ref',
          ref: 'transaction',
          required: true,
          help: 'The transaction id (starts with txn_).',
          example: '{{txn_fund}}',
        },
      ],
    },
    {
      id: 'get-by-reference',
      title: 'Get by reference',
      method: 'GET',
      path: '/transactions/reference/{reference}',
      summary: 'Finds a transaction by the reference you gave it.',
      details:
        'Handy for checking a queued transaction: the original row keeps status `QUEUED`, and the worker records the applied copy as `<reference>_q`. Ask for `ui-transfer-…_q` to see whether it went through.',
      successStatus: 200,
      fields: [
        {
          name: 'reference',
          label: 'Reference',
          in: 'path',
          kind: 'text',
          required: true,
          help: 'The exact reference, e.g. ui-transfer-123. Add _q to look up the worker’s applied copy of a queued transaction.',
          example: 'seed-fund-{{run}}',
        },
      ],
    },
    {
      id: 'list',
      title: 'List transactions',
      method: 'GET',
      path: '/transactions',
      summary: 'Lists transactions, newest first, 20 per page by default.',
      details:
        'Filter with query parameters named `<field>_<operator>`, e.g. `status_eq=APPLIED` or `balance_id_eq=bln_…`. A bad `limit` is not an error: it becomes 20, and anything above 100 becomes 100.',
      successStatus: 200,
      fields: [
        { name: 'limit', label: 'Limit', in: 'query', kind: 'number', help: 'Rows per page (1–100).', default: 20, example: 10 },
        { name: 'offset', label: 'Offset', in: 'query', kind: 'number', help: 'How many rows to skip — for paging.', example: 0, advanced: true },
        {
          name: 'status_eq',
          label: 'Status',
          in: 'query',
          kind: 'select',
          help: 'Only rows in this status.',
          example: 'APPLIED',
          options: [
            { value: 'APPLIED', label: 'APPLIED — money moved' },
            { value: 'QUEUED', label: 'QUEUED — waiting for the worker' },
            { value: 'INFLIGHT', label: 'INFLIGHT — a hold' },
            { value: 'VOID', label: 'VOID — a voided hold' },
            { value: 'SCHEDULED', label: 'SCHEDULED — waiting for scheduled_for' },
            { value: 'REJECTED', label: 'REJECTED — failed in the worker' },
          ],
        },
        { name: 'currency_eq', label: 'Currency', in: 'query', kind: 'text', help: 'Only rows in this currency.', example: 'USD', advanced: true },
        {
          name: 'balance_id_eq',
          label: 'Touches balance',
          in: 'query',
          kind: 'ref',
          ref: 'balance',
          help: 'Only rows where this balance is the source or the destination.',
          advanced: true,
        },
      ],
    },
    {
      id: 'filter',
      title: 'Filter transactions',
      method: 'POST',
      path: '/transactions/filter',
      summary: 'Searches transactions with a list of filters, sorting and an optional total count.',
      details:
        '`balance_id` matches either side (source or destination); `indicator` matches the indicator of either balance. `amount` is in normal units. Filter on metadata with `meta_data.<key>`. With `include_count: true` the answer is `{ data, total_count }`; without it, a plain list.',
      successStatus: 200,
      tips: ['An unknown field or operator is rejected with 400 GEN_VALIDATION_ERROR — try it with "Send anyway".'],
      fields: [
        {
          name: 'filters',
          label: 'Filters',
          in: 'body',
          kind: 'filters',
          filterFields: TRANSACTION_FILTER_FIELDS,
          help: 'Every row is one condition: field, operator, value. "in" takes a comma-separated list.',
          example: [
            { field: 'balance_id', operator: 'eq', value: '{{bal_alice}}' },
            { field: 'status', operator: 'in', values: ['APPLIED', 'INFLIGHT'] },
          ],
        },
        {
          name: 'logical_operator',
          label: 'Combine with',
          in: 'body',
          kind: 'select',
          help: 'and = all filters must match; or = any filter may match.',
          example: 'and',
          options: [
            { value: 'and', label: 'and — all must match' },
            { value: 'or', label: 'or — any may match' },
          ],
          advanced: true,
        },
        { name: 'limit', label: 'Limit', in: 'body', kind: 'number', help: 'Max rows (1–100).', example: 20 },
        { name: 'offset', label: 'Offset', in: 'body', kind: 'number', help: 'Rows to skip — for paging.', advanced: true },
        { name: 'sort_by', label: 'Sort by', in: 'body', kind: 'text', help: 'Field to sort on, e.g. created_at.', example: 'created_at', advanced: true },
        {
          name: 'sort_order',
          label: 'Sort order',
          in: 'body',
          kind: 'select',
          help: 'asc = oldest first, desc = newest first.',
          example: 'desc',
          options: [
            { value: 'asc', label: 'asc' },
            { value: 'desc', label: 'desc' },
          ],
          advanced: true,
        },
        { name: 'include_count', label: 'Include total count', in: 'body', kind: 'boolean', help: 'Also return how many rows match in total (the answer becomes { data, total_count }).', example: true },
      ],
    },
    {
      id: 'lineage',
      title: 'Fund lineage of a transaction',
      method: 'GET',
      path: '/transactions/{id}/lineage',
      summary: 'Shows which earlier deposits a transaction’s money came from.',
      details:
        'Lineage is only recorded for balances created with `track_fund_lineage: true`. For anything else the answer is an empty `shadow_transactions` list — that is normal, not an error. Try it on the seeded lineage debit.',
      successStatus: 200,
      fields: [
        {
          name: 'id',
          label: 'Transaction',
          in: 'path',
          kind: 'ref',
          ref: 'transaction',
          required: true,
          help: 'The transaction id (starts with txn_).',
          example: '{{txn_lineage_out}}',
        },
      ],
    },
    {
      id: 'recover',
      title: 'Recover stuck queued transactions',
      method: 'POST',
      path: '/transactions/recover',
      summary: 'Re-drives QUEUED transactions older than a threshold that have lost their queue entry.',
      details:
        'An operator tool. Normally the worker applies every queued row within moments; if one got stuck (for example the queue lost it), this puts it through again. The answer is `{ recovered, threshold }` — `recovered: 0` just means nothing was stuck.',
      successStatus: 200,
      tips: ['The threshold is a Go-style duration (90s, 5m, 1h). Below 2m, or unparseable like "banana", is 400 GEN_VALIDATION_ERROR.'],
      fields: [
        {
          name: 'threshold',
          label: 'Older than',
          in: 'query',
          kind: 'text',
          help: 'Only rows queued at least this long ago. Defaults to 2m, the minimum.',
          example: '5m',
          placeholder: '2m',
        },
      ],
    },
  ],
  browse: {
    path: '/transactions?limit=50',
    columns: [
      { key: 'transaction_id', label: 'Id' },
      { key: 'reference', label: 'Reference' },
      { key: 'amount', label: 'Amount' },
      { key: 'currency', label: 'Currency' },
      { key: 'status', label: 'Status' },
      { key: 'source', label: 'Source' },
      { key: 'destination', label: 'Destination' },
      { key: 'created_at', label: 'Created' },
    ],
    emptyText: 'No transactions yet. Click "Seed demo data" in the top bar, or use "Fund a balance from @World" in the Try it tab.',
  },
};
