import type { FeatureSpec } from './types';

/**
 * Source of truth for fields: src/main/java/com/jblink/ledger/web/dto/request/BulkTransactionRequest.java,
 * RecordTransactionRequest.java (each item), RefundTransactionRequest.java,
 * BulkTransactionController.java and RefundController.java.
 */
export const bulkRefunds: FeatureSpec = {
  slug: 'bulk-refunds',
  title: 'Bulk & refunds',
  group: 'Money movement',
  icon: 'Layers',
  tagline: 'Send many transactions in one batch, and undo a transaction with a refund.',
  intro: `**Bulk** lets you send a whole list of transactions in one request, such as a payroll run or a day of card settlements. Each item is exactly a \`POST /transactions\` body. Every item is checked first, and nothing is written until all of them pass. Then Jblink records the batch under one \`batch_id\` (\`bulk_…\`).

With \`atomic: true\` the batch is all or nothing. If one item fails while being applied, the items already applied are refunded automatically and the rest are not processed. With \`run_async: true\` Jblink answers **202 Accepted** at once and works through the batch in the background.

A **refund** undoes a transaction by recording a new one that moves the same amount back, from the old destination to the old source. You never send an amount. The original stays in the history, and the refund points to it through \`parent_transaction\`, with the reference \`<original id>_refund\`. Each transaction can be refunded only once.`,
  diagram: `  BULK   POST /transactions/bulk  { transactions: [ t1, t2, t3 ] }
         validate all ─▶ record as batch bulk_…
           ├─ (default)       201 { batch_id, status, transaction_count }
           ├─ run_async       202 { status: "processing" }   work continues
           └─ atomic + t2 fails → t1 refunded, t3 skipped, error names t2

  REFUND POST /refund-transaction/{txn}
         original  @World ── 25 ──▶ Bob          (APPLIED)
         refund    Bob    ── 25 ──▶ @World       reference: <txn>_refund`,
  concepts: ['bulk', 'reversal', 'atomic', 'clearing-batch', 'fx-paired-legs', 'refund', 'transaction', 'reference', 'idempotency', 'skip-queue', 'queue', 'dry-run', 'inflight', 'world', 'error-envelope', 'rate-limit'],
  folders: ['08', '20'],
  related: ['transactions', 'holds', 'balances'],
  endpoints: [
    {
      id: 'bulk',
      title: 'Record a batch',
      method: 'POST',
      path: '/transactions/bulk',
      summary: 'Records a list of transactions as one batch and returns its batch_id.',
      details:
        'The batch-level flags apply to every item: `inflight` (every item becomes a hold), `atomic`, `skip_queue` and `run_async`. Answers:\n\n- **201** `{ batch_id, status, transaction_count }` — `status` is `applied`, `queued` or `inflight`\n- **202** `{ message, batch_id, status: "processing" }` with `run_async: true`\n- **200** a preview of every item with `dry_run: true`\n- an error naming the failing item, e.g. `transactions[1]`, plus the `batch_id`',
      successStatus: 201,
      tips: [
        'Every item needs its own fresh reference. "Fill example" adds the run suffix; to send the batch again, change each reference (e.g. add -2).',
        'With atomic, a failure while applying refunds the items already applied — they are reversed by refunds, not rolled back, so you will see both rows in the history.',
        'An empty list is 400 TXN_BULK_EMPTY; too many items (or split legs) is 400 TXN_BULK_LIMIT_EXCEEDED.',
        'Put dry_run on the batch, not on an item — an item’s own dry_run on a real batch is refused.',
        'A batch id works with refunds: POST /refund-transaction/bulk_… refunds every item of the batch.',
      ],
      fields: [
        {
          name: 'transactions',
          label: 'Transactions',
          in: 'body',
          kind: 'json',
          required: true,
          help: 'A JSON list of POST /transactions bodies. Each needs amount (or precise_amount), precision, currency, reference, description, source and destination.',
          example: [
            {
              precision: 100,
              currency: 'USD',
              amount: 40,
              reference: 'ui-bulk1-{{run}}',
              description: 'Bulk 1: top up Bob',
              source: '@World',
              destination: '{{bal_bob}}',
              allow_overdraft: true,
            },
            {
              precision: 100,
              currency: 'USD',
              amount: 15,
              reference: 'ui-bulk2-{{run}}',
              description: 'Bulk 2: Bob pays Alice',
              source: '{{bal_bob}}',
              destination: '{{bal_alice}}',
            },
          ],
        },
        {
          name: 'atomic',
          label: 'Atomic (all or nothing)',
          in: 'body',
          kind: 'boolean',
          help: 'If any item fails while being applied, refund the ones already applied and stop. Off: each item stands on its own.',
          example: true,
        },
        {
          name: 'skip_queue',
          label: 'Apply now (skip_queue)',
          in: 'body',
          kind: 'boolean',
          help: 'On: items are applied before the response (status applied). Off: they are queued for the worker (status queued).',
          example: true,
        },
        {
          name: 'run_async',
          label: 'Run in background (run_async)',
          in: 'body',
          kind: 'boolean',
          help: 'Answer 202 immediately with status "processing" and work through the batch afterwards. Look the items up by reference later.',
        },
        {
          name: 'inflight',
          label: 'As holds (inflight)',
          in: 'body',
          kind: 'boolean',
          help: 'Every item becomes a hold (status inflight) that you commit or void on the Holds page.',
          advanced: true,
        },
        {
          name: 'dry_run',
          label: 'Dry run (preview only)',
          in: 'body',
          kind: 'boolean',
          help: 'Validate every item and preview the balances; nothing is written.',
          advanced: true,
        },
      ],
    },
    {
      id: 'refund',
      title: 'Refund a transaction',
      method: 'POST',
      path: '/refund-transaction/{id}',
      summary: 'Reverses a transaction: moves its full amount back from the destination to the source.',
      details:
        'Refund rules:\n\n- only `APPLIED` (or `VOID`) transactions can be refunded — a hold that is still `INFLIGHT` is 400 TXN_INVALID_STATUS_ACTION; refund its commit child instead\n- the amount is always the original amount, you cannot send one\n- a transaction can be refunded once: again is 409 TXN_ALREADY_REFUNDED\n- the refund’s reference is `<original id>_refund`, and `parent_transaction` points at the original\n- a split parent or a `bulk_…` batch id refunds every leg; the answer is the first leg’s refund\n\nThe body is optional. Without one the refund is queued and copies the original’s description and metadata. 201 with the refund; with `dry_run` a 200 preview.',
      successStatus: 201,
      tips: [
        'A refund always runs with allow_overdraft: true, so it succeeds even if the old destination has already spent the money — that balance simply goes negative.',
        'Use the seeded "Refundable payment", or create a fresh one with "Fund a balance from @World" on the Transactions page.',
      ],
      fields: [
        {
          name: 'id',
          label: 'Transaction to refund',
          in: 'path',
          kind: 'ref',
          ref: 'transaction',
          required: true,
          help: 'The original transaction id (txn_…), or a batch id (bulk_…) to refund a whole batch.',
          example: '{{txn_refundable}}',
        },
        {
          name: 'skip_queue',
          label: 'Apply now (skip_queue)',
          in: 'body',
          kind: 'boolean',
          help: 'On: the refund is applied before the response (status APPLIED). Off (default): it is QUEUED for the worker.',
          example: true,
        },
        {
          name: 'description',
          label: 'Description',
          in: 'body',
          kind: 'text',
          help: 'Note for the refund row. Empty = copy the original’s description.',
          example: 'Customer refund',
        },
        {
          name: 'meta_data',
          label: 'Metadata',
          in: 'body',
          kind: 'json',
          help: 'Extra JSON stored with the refund, such as the reason.',
          example: { reason: 'dispute' },
        },
        {
          name: 'dry_run',
          label: 'Dry run (preview only)',
          in: 'body',
          kind: 'boolean',
          help: 'Show the reversal and the resulting balances without writing it.',
          advanced: true,
        },
      ],
    },
    {
      id: 'reverse',
      title: 'Reverse a transaction',
      method: 'POST',
      path: '/transactions/{id}/reverse',
      summary: 'Corrects an APPLIED transaction by posting its exact opposite at once, linked to the original.',
      details:
        'Posted money is never edited or deleted, not even by Jblink itself: the database refuses it. A **reversal** is the correction:\n\n- it is applied immediately (status `APPLIED`), source and destination swapped, same amount and currency\n- its reference is `<original id>_reversal`, `parent_transaction` is the original, and `meta_data.reversal_of` names the original\n- a transaction is corrected once: a second reversal, or a reversal after a refund, is 409 TXN_ALREADY_REVERSED\n- only `APPLIED` transactions: a hold, a queued one or a reversal itself is 400 TXN_INVALID_STATUS_ACTION; an unknown id is 404 TXN_NOT_FOUND\n\nNo body. 201 with the reversal.',
      successStatus: 201,
      tips: [
        'Like a refund, a reversal runs with allow_overdraft: true, so a correction can always be posted.',
        'Several reversal requests at the same time still give exactly one reversal; the others get 409.',
      ],
      fields: [
        {
          name: 'id',
          label: 'Transaction to reverse',
          in: 'path',
          kind: 'ref',
          ref: 'transaction',
          required: true,
          help: 'The APPLIED transaction (txn_…) to correct. Fill example picks the seeded "Reversible payment", not the one the refund form uses: a payment can be corrected only once, by a refund or a reversal.',
          example: '{{txn_reversible}}',
        },
      ],
    },
  ],
  browse: {
    path: '/transactions?limit=50',
    columns: [
      { key: 'transaction_id', label: 'Id' },
      { key: 'reference', label: 'Reference' },
      { key: 'parent_transaction', label: 'Parent' },
      { key: 'amount', label: 'Amount' },
      { key: 'status', label: 'Status' },
      { key: 'source', label: 'Source' },
      { key: 'destination', label: 'Destination' },
      { key: 'created_at', label: 'Created' },
    ],
    emptyText: 'No transactions yet. Click "Seed demo data" in the top bar, or record a batch in the Try it tab.',
  },
};
