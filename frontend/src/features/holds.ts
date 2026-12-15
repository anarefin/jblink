import type { FeatureSpec } from './types';
import { recordTransactionFields } from './transactions';

/**
 * Source of truth for fields: src/main/java/com/jblink/ledger/web/dto/request/RecordTransactionRequest.java (with
 * inflight: true), InflightUpdateRequest.java, BulkInflightCommitRequest.java,
 * BulkInflightVoidRequest.java, InflightTransactionController.java and BulkInflightController.java.
 */
export const holds: FeatureSpec = {
  slug: 'holds',
  title: 'Holds (inflight)',
  group: 'Money movement',
  icon: 'Hand',
  tagline: 'Reserve money now, then commit it (in one go or in parts) or void it later.',
  intro: `A **hold** — Jblink calls it an **inflight** transaction — sets money aside without moving it yet. Think of a hotel deposit or a card authorisation: the guest can’t spend the money, but the hotel doesn’t own it either. While the hold is open, the amount sits in the balances’ \`inflight_*\` fields and leaves the source’s available money.

You create a hold with the normal \`POST /transactions\`, adding \`inflight: true\`. Later you **commit** it (the money really moves) or **void** it (the money goes back). You can commit part of it, several times, and void the rest.

Every commit and void is recorded as a new **child** transaction whose \`parent_transaction\` is the hold. The hold itself keeps the status \`INFLIGHT\`. A commit child is \`APPLIED\` and a void child is \`VOID\`.

A hold can also settle on its own. With \`inflight_expiry_date\`, Jblink voids what is left when that time passes. With \`inflight_commit_date\`, it commits what is left.`,
  diagram: `  create  POST /transactions  { inflight: true, amount: 200 }
          Alice ──[ 200 held ]──▶ Bob           hold status: INFLIGHT

  commit  PUT /transactions/inflight/{id}  { status: "commit", amount: 50 }
          Alice ── 50 ──▶ Bob   [ 150 still held ]   child: APPLIED

  void    PUT /transactions/inflight/{id}  { status: "void" }
          [ 150 ] ──▶ back to Alice                  child: VOID

  timers  inflight_expiry_date → auto-void · inflight_commit_date → auto-commit`,
  concepts: ['inflight', 'commit', 'void', 'transaction', 'reference', 'idempotency', 'skip-queue', 'queue', 'dry-run', 'bulk', 'amount', 'precise-amount'],
  folders: ['07'],
  related: ['transactions', 'balances', 'bulk-refunds'],
  endpoints: [
    {
      id: 'create',
      title: 'Create a hold',
      method: 'POST',
      path: '/transactions',
      summary: 'Reserves an amount from the source for the destination without moving it yet (POST /transactions with inflight: true).',
      details:
        'Answers 201 with the hold; `status` is `INFLIGHT` when applied now (`skip_queue: true`), or `QUEUED` until the worker applies it. Copy its `transaction_id` — you need it to commit or void. Open the source balance afterwards: `inflight_debit_balance` shows the reserved amount.',
      successStatus: 201,
      tips: [
        'Every new hold needs a fresh reference. "Fill example" adds the run suffix; to create another, change the reference (e.g. add -2), otherwise you get the first hold replayed or 409 TXN_IDEMPOTENCY_MISMATCH.',
        'The source must have enough money to hold — otherwise 400 TXN_INSUFFICIENT_FUNDS, as for a normal transfer.',
        'Set "Hold expires at" a few seconds ahead and watch the remainder get voided automatically.',
      ],
      fields: recordTransactionFields({
        examples: {
          amount: 200,
          reference: 'ui-hold-{{run}}',
          description: 'Hotel deposit',
          inflight_expiry_date: '2030-01-01T00:00:00Z',
          meta_data: { channel: 'console', purpose: 'deposit' },
        },
        defaults: { inflight: true, skip_queue: true },
        promote: ['inflight', 'inflight_expiry_date', 'inflight_commit_date'],
        omit: ['atomic', 'scheduled_for', 'sources', 'destinations'],
      }),
    },
    {
      id: 'commit',
      title: 'Commit a hold',
      method: 'PUT',
      path: '/transactions/inflight/{id}',
      summary: 'Moves held money for real — all of what is left, or only part of it.',
      details:
        'Leave the amount empty to commit everything still held. Give `amount` (or `precise_amount` in minor units) for a **partial commit**; you can partially commit several times until nothing is left. Each commit is a new child transaction with `status: APPLIED` and `parent_transaction` set to the hold.\n\nWith `skip_queue: true` the child comes back directly. Without it the answer is the still-`INFLIGHT` hold plus `"queued": true`; the worker settles it shortly after.',
      successStatus: 200,
      tips: [
        'Committing more than the hold is 400 TXN_COMMIT_AMOUNT_EXCEEDED; commit after a void is 409 TXN_ALREADY_VOIDED.',
        'A status other than commit or void is 400 TXN_INVALID_STATUS_ACTION.',
        'If a queued action on the same hold has not been processed yet, a different second action can be refused with 409 — wait a moment and retry.',
        'reference is optional here; give one (fresh each time) if you want to find the child later by reference.',
      ],
      fields: [
        {
          name: 'id',
          label: 'Hold',
          in: 'path',
          kind: 'ref',
          ref: 'transaction',
          required: true,
          help: 'The hold’s transaction id (the INFLIGHT parent, not a child).',
          example: '{{hold_1}}',
        },
        {
          name: 'status',
          label: 'Action',
          in: 'body',
          kind: 'select',
          required: true,
          help: 'commit moves the money; void releases it.',
          default: 'commit',
          example: 'commit',
          options: [
            { value: 'commit', label: 'commit — move the held money' },
            { value: 'void', label: 'void — release it back to the source' },
          ],
        },
        {
          name: 'amount',
          label: 'Amount to commit',
          in: 'body',
          kind: 'number',
          help: 'Normal units, e.g. 50 of a 200 hold. Empty = everything still held.',
          example: 50,
        },
        {
          name: 'skip_queue',
          label: 'Apply now (skip_queue)',
          in: 'body',
          kind: 'boolean',
          help: 'On: settled before the response, which is the child transaction. Off: queued; the response is the hold with "queued": true.',
          default: true,
        },
        {
          name: 'reference',
          label: 'Reference',
          in: 'body',
          kind: 'text',
          help: 'Optional reference for the child transaction. Must be fresh each time.',
          example: 'ui-hold-commit-{{run}}',
        },
        {
          name: 'precise_amount',
          label: 'Precise amount (minor units)',
          in: 'body',
          kind: 'number',
          help: 'Instead of amount: whole minor units, e.g. 5000 for 50.00. Wins over amount.',
          advanced: true,
        },
        {
          name: 'dry_run',
          label: 'Dry run (preview only)',
          in: 'body',
          kind: 'boolean',
          help: 'Show what the commit would do to each balance, without settling anything.',
          advanced: true,
        },
      ],
    },
    {
      id: 'void',
      title: 'Void a hold',
      method: 'PUT',
      path: '/transactions/inflight/{id}',
      summary: 'Releases whatever is still held back to the source. Nothing moves to the destination.',
      details:
        'The answer is a child transaction with `status: VOID` whose amount is the remainder (e.g. 150 after a 50 partial commit of a 200 hold). After a void the hold is finished: further commits or voids are 409 TXN_ALREADY_VOIDED.',
      successStatus: 200,
      destructive: true,
      tips: ['A void has no amount — it always releases the whole remainder.'],
      fields: [
        {
          name: 'id',
          label: 'Hold',
          in: 'path',
          kind: 'ref',
          ref: 'transaction',
          required: true,
          help: 'The hold’s transaction id.',
          example: '{{hold_1}}',
        },
        {
          name: 'status',
          label: 'Action',
          in: 'body',
          kind: 'select',
          required: true,
          help: 'Leave on void. (commit lives in "Commit a hold".)',
          default: 'void',
          example: 'void',
          options: [
            { value: 'void', label: 'void — release it back to the source' },
            { value: 'commit', label: 'commit — move the held money' },
          ],
        },
        {
          name: 'skip_queue',
          label: 'Apply now (skip_queue)',
          in: 'body',
          kind: 'boolean',
          help: 'On: voided before the response. Off: queued; the response is the hold with "queued": true.',
          default: true,
        },
        {
          name: 'reference',
          label: 'Reference',
          in: 'body',
          kind: 'text',
          help: 'Optional reference for the void child. Must be fresh each time.',
          example: 'ui-hold-void-{{run}}',
        },
        {
          name: 'dry_run',
          label: 'Dry run (preview only)',
          in: 'body',
          kind: 'boolean',
          help: 'Show what the void would release, without doing it.',
          advanced: true,
        },
      ],
    },
    {
      id: 'bulk-commit',
      title: 'Commit many holds',
      method: 'POST',
      path: '/transactions/inflight/bulk/commit',
      summary: 'Commits up to 100 holds in one call, each fully or partially.',
      details:
        'Every item is `{ transaction_id }` (commit everything left) or `{ transaction_id, amount }` / `{ transaction_id, precise_amount }` (partial). The answer is always 200 with `{ succeeded, failed, results }` — one result per item, so an unknown or already-voided hold shows up as a failed item rather than failing the whole call.',
      successStatus: 200,
      tips: [
        'An empty list is 400 TXN_BULK_EMPTY; more than 100 is 400 TXN_BULK_LIMIT_EXCEEDED.',
        'dry_run goes on the request, not on an item — an item’s own dry_run is refused.',
      ],
      fields: [
        {
          name: 'transactions',
          label: 'Holds to commit',
          in: 'body',
          kind: 'json',
          required: true,
          help: 'A list of { transaction_id, amount? }. No amount = commit the full remainder.',
          example: [{ transaction_id: '{{hold_2}}' }, { transaction_id: '{{hold_3}}', amount: 10 }],
        },
        {
          name: 'skip_queue',
          label: 'Apply now (skip_queue)',
          in: 'body',
          kind: 'boolean',
          help: 'On: each commit is settled before the response. Off: each is queued for the worker.',
          default: true,
        },
        {
          name: 'dry_run',
          label: 'Dry run (preview only)',
          in: 'body',
          kind: 'boolean',
          help: 'One preview per item; nothing is settled.',
          advanced: true,
        },
      ],
    },
    {
      id: 'bulk-void',
      title: 'Void many holds',
      method: 'POST',
      path: '/transactions/inflight/bulk/void',
      summary: 'Voids up to 100 holds in one call, releasing each remainder.',
      details: 'Takes a plain list of hold ids. As with bulk commit the answer is 200 with one result per item.',
      successStatus: 200,
      destructive: true,
      tips: ['An empty list is 400 TXN_BULK_EMPTY.'],
      fields: [
        {
          name: 'transaction_ids',
          label: 'Holds to void',
          in: 'body',
          kind: 'json',
          required: true,
          help: 'A JSON list of hold ids, e.g. ["txn_…", "txn_…"].',
          example: ['{{hold_3}}'],
        },
        {
          name: 'skip_queue',
          label: 'Apply now (skip_queue)',
          in: 'body',
          kind: 'boolean',
          help: 'On: each void happens before the response. Off: each is queued.',
          default: true,
        },
        {
          name: 'dry_run',
          label: 'Dry run (preview only)',
          in: 'body',
          kind: 'boolean',
          help: 'One preview per item; nothing is voided.',
          advanced: true,
        },
      ],
    },
  ],
  browse: {
    path: '/transactions?status_eq=INFLIGHT&limit=50',
    columns: [
      { key: 'transaction_id', label: 'Id' },
      { key: 'reference', label: 'Reference' },
      { key: 'amount', label: 'Held' },
      { key: 'currency', label: 'Currency' },
      { key: 'source', label: 'Source' },
      { key: 'destination', label: 'Destination' },
      { key: 'inflight_expiry_date', label: 'Expires' },
      { key: 'created_at', label: 'Created' },
    ],
    emptyText: 'No holds yet. Click "Seed demo data" in the top bar, or use "Create a hold" in the Try it tab. (Holds stay INFLIGHT even after commit/void — the children carry the outcome.)',
  },
};
