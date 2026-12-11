import type { Tutorial } from './types';
import { errCode, json, money, short } from './helpers';

export const reconciliation: Tutorial = {
  slug: 'reconciliation',
  title: 'Reconciliation: does the bank agree?',
  summary:
    'Record a payment, describe how to match it with a matching rule, then hand Jblink a bank statement and see which lines it matched and which it could not explain.',
  minutes: 6,
  level: 'Intermediate',
  concepts: ['reconciliation', 'matching-rule', 'external-transaction', 'reference'],
  related: [
    { href: '/reconciliation', label: 'Reconciliation' },
    { href: '/transactions', label: 'Transactions' },
  ],
  steps: [
    {
      title: 'Create a ledger',
      explain: `**Reconciliation** means checking your ledger against an outside record, usually a bank or payment-provider statement. Every line should exist in both places. Anything that doesn't is a problem to look into.

First, our own ledger.`,
      concepts: ['reconciliation', 'ledger'],
      request: { method: 'POST', path: '/ledgers', credential: 'console', body: json({ name: 'Recon tutorial {{run}}' }) },
      expectStatus: [201],
      capture: { tut_ledger: 'ledger_id' },
      takeaway: (b) => `Ledger "${b.name}" created (${short(b.ledger_id)}).`,
    },
    {
      title: "Create a merchant's wallet",
      explain: `A merchant that gets card payments settled by its bank.`,
      concepts: ['balance'],
      request: {
        method: 'POST',
        path: '/balances',
        credential: 'console',
        body: json({ ledger_id: '{{tut_ledger}}', currency: 'USD', precision: 100, meta_data: { owner: 'merchant' } }),
      },
      expectStatus: [201],
      capture: { tut_merchant: 'balance_id' },
      takeaway: (b) => `Merchant wallet ${short(b.balance_id)} created.`,
    },
    {
      title: 'Record a 42.50 card settlement',
      explain: `This is what **our ledger** believes: 42.50 USD arrived under reference \`settle-{{run}}\`. Later the bank statement will include a line with the same reference and amount.`,
      concepts: ['reference'],
      request: {
        method: 'POST',
        path: '/transactions',
        credential: 'console',
        body: json({
          amount: 42.5,
          precision: 100,
          currency: 'USD',
          reference: 'settle-{{run}}',
          description: 'Card settlement',
          source: '@World',
          destination: '{{tut_merchant}}',
          allow_overdraft: true,
          skip_queue: true,
        }),
      },
      expectStatus: [201],
      capture: { tut_settlement: 'transaction_id' },
      takeaway: (b) =>
        `Recorded ${money(b.precise_amount, b.precision, b.currency)} as ${short(b.transaction_id)} with reference "${b.reference}". This is the internal side of the comparison.`,
    },
    {
      title: 'Create a matching rule',
      explain: `A **matching rule** tells Jblink when an internal transaction and a bank line count as "the same". This rule says:

- the \`amount\` must be equal, with an \`allowable_drift\` of 0.01 (1%) to absorb tiny fee or rounding differences
- the \`reference\` must be exactly equal`,
      concepts: ['matching-rule'],
      request: {
        method: 'POST',
        path: '/reconciliation/matching-rules',
        credential: 'console',
        body: json({
          name: 'Amount + reference {{run}}',
          description: 'Same reference, amount within 1%',
          criteria: [
            { field: 'amount', operator: 'equals', allowable_drift: 0.01 },
            { field: 'reference', operator: 'equals' },
          ],
        }),
      },
      expectStatus: [201],
      capture: { tut_rule: 'rule_id' },
      takeaway: (b) =>
        `Rule ${short(b.rule_id)} saved with ${Array.isArray(b.criteria) ? b.criteria.length : '?'} criteria: ${Array.isArray(b.criteria) ? b.criteria.map((c: { field: string; operator: string }) => `${c.field} ${c.operator}`).join(' AND ') : ''}. Rules are reusable, so you'd normally create a few once and use them every day.`,
    },
    {
      title: 'Start without a statement (this should fail)',
      explain: `A deliberate mistake: ask Jblink to reconcile, but send no bank lines. With nothing to compare there is no work to do. **We expect 400.**`,
      concepts: ['reconciliation'],
      request: {
        method: 'POST',
        path: '/reconciliation/start-instant',
        credential: 'console',
        body: json({ strategy: 'one_to_one', matching_rule_ids: ['{{tut_rule}}'], external_transactions: [] }),
      },
      expectStatus: [400],
      hint: 'We expected 400 RECON_EXTERNAL_TXNS_REQUIRED.',
      takeaway: (b) => `Refused with ${errCode(b) ?? 'an error'}: "${b?.error_detail?.message ?? ''}". Validation errors are cheap to hit and easy to fix.`,
    },
    {
      title: 'Reconcile a two-line bank statement',
      explain: `Now the real thing. **Instant** reconciliation takes the bank lines (**external transactions**) straight in the request body, with no file upload. The statement has two lines:

- 42.50 with reference \`settle-{{run}}\`, which should match the settlement we recorded
- 13.00 with reference \`mystery-{{run}}\`, which our ledger has never seen

\`one_to_one\` means each bank line can match at most one ledger transaction.`,
      concepts: ['reconciliation', 'external-transaction'],
      request: {
        method: 'POST',
        path: '/reconciliation/start-instant',
        credential: 'console',
        body: json({
          strategy: 'one_to_one',
          matching_rule_ids: ['{{tut_rule}}'],
          external_transactions: [
            {
              id: 'bank-1-{{run}}',
              amount: 42.5,
              currency: 'USD',
              reference: 'settle-{{run}}',
              description: 'Card settlement',
              date: '{{now}}',
              source: 'bank',
            },
            {
              id: 'bank-2-{{run}}',
              amount: 13,
              currency: 'USD',
              reference: 'mystery-{{run}}',
              description: 'Unknown deposit',
              date: '{{now}}',
              source: 'bank',
            },
          ],
        }),
      },
      expectStatus: [200],
      capture: { tut_recon: 'reconciliation_id' },
      takeaway: (b) =>
        `Jblink started reconciliation ${short(b.reconciliation_id)} and returned its id straight away. It matches in the background, so a large statement doesn't block your request. Next we fetch the result.`,
    },
    {
      title: 'Read the result',
      explain: `Fetch the reconciliation by id. \`status\` says whether it has finished. \`matched_transactions\` and \`unmatched_transactions\` count the bank lines.`,
      concepts: ['reconciliation'],
      request: { method: 'GET', path: '/reconciliation/{{tut_recon}}', credential: 'console' },
      expectStatus: [200],
      hint: 'If status is still "in_progress", wait a second and run this step again.',
      takeaway: (b) =>
        b.status === 'completed'
          ? `Status ${b.status}: ${b.matched_transactions} matched and ${b.unmatched_transactions} unmatched. The 42.50 line found its twin in our ledger through the rule (same reference, amount within drift). The 13.00 "mystery" line didn't. In real life that is the line a finance team investigates: money the bank saw but the ledger never recorded.`
          : `Status is "${b.status}", so it is still working. Run this step again in a moment to see the final counts.`,
    },
  ],
};
