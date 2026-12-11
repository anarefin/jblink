import type { Tutorial } from './types';
import { errCode, json, money, short } from './helpers';

const PAYMENT = {
  amount: 25,
  precision: 100,
  currency: 'USD',
  reference: 'coffee-{{run}}',
  description: 'Coffee and a muffin',
  source: '@World',
  destination: '{{tut_shop}}',
  allow_overdraft: true,
  skip_queue: true,
};

export const refundsIdempotency: Tutorial = {
  slug: 'refunds-idempotency',
  title: 'Retries, duplicates and refunds',
  summary:
    'Networks fail and clients retry. See how a reference stops a payment from being charged twice, what happens when you reuse it by mistake, and how refunds reverse money exactly once.',
  minutes: 6,
  level: 'Intermediate',
  concepts: ['reference', 'idempotency', 'refund'],
  related: [
    { href: '/transactions', label: 'Transactions' },
    { href: '/bulk-refunds', label: 'Bulk & refunds' },
  ],
  steps: [
    {
      title: 'Create a ledger',
      explain: `As always, we start from a clean ledger of our own.`,
      concepts: ['ledger'],
      request: { method: 'POST', path: '/ledgers', credential: 'console', body: json({ name: 'Refunds tutorial {{run}}' }) },
      expectStatus: [201],
      capture: { tut_ledger: 'ledger_id' },
      takeaway: (b) => `Ledger "${b.name}" created (${short(b.ledger_id)}).`,
    },
    {
      title: "Create the coffee shop's wallet",
      explain: `A coffee shop that takes card payments. Its customers pay from outside the ledger (\`@World\`) into this wallet.`,
      concepts: ['balance'],
      request: {
        method: 'POST',
        path: '/balances',
        credential: 'console',
        body: json({ ledger_id: '{{tut_ledger}}', currency: 'USD', precision: 100, meta_data: { owner: 'coffee-shop' } }),
      },
      expectStatus: [201],
      capture: { tut_shop: 'balance_id' },
      takeaway: (b) => `Shop wallet ${short(b.balance_id)} created with ${money(b.balance, b.precision, b.currency)}.`,
    },
    {
      title: 'Take a 25.00 payment',
      explain: `A customer pays 25.00. The important field here is \`reference\`, a unique id **you** choose for each real-world payment, such as your order number.

Jblink remembers every reference. If the same request arrives twice, it knows it is a retry.`,
      concepts: ['reference', 'idempotency'],
      request: { method: 'POST', path: '/transactions', credential: 'console', body: json(PAYMENT) },
      expectStatus: [201],
      capture: { tut_payment: 'transaction_id' },
      takeaway: (b) =>
        `201 Created: payment ${short(b.transaction_id)} for ${money(b.precise_amount, b.precision, b.currency)} is ${b.status}, under reference "${b.reference}".`,
    },
    {
      title: 'Send the exact same payment again (a retry)',
      explain: `Imagine the response to the last step got lost on a flaky network, so your app sends it again. Did the customer just pay twice?

We send **byte-for-byte the same body**. A safe ledger answers with the original transaction and moves no money. This is called **idempotency**.`,
      concepts: ['idempotency'],
      request: { method: 'POST', path: '/transactions', credential: 'console', body: json(PAYMENT) },
      expectStatus: [200],
      hint: 'We expected 200 with an Idempotent-Replayed header. A 201 would mean the first payment step did not use this reference. Use "Start over" and run the steps in order.',
      takeaway: (b, _s, h) =>
        `200 OK, not 201 Created, with header Idempotent-Replayed: ${h['idempotent-replayed'] ?? '(missing)'}. The transaction id ${short(b.transaction_id)} is the same one as before. No new money moved, so the retry was harmless. Your app can always retry with the same reference.`,
    },
    {
      title: 'Reuse the reference with a different amount (this should fail)',
      explain: `Now a bug: same reference, but the amount is 99.00 instead of 25.00. That is not a retry. It is two different payments sharing one id. Jblink can't guess which one you meant, so it refuses. **We expect 409 Conflict.**`,
      concepts: ['idempotency', 'reference'],
      request: {
        method: 'POST',
        path: '/transactions',
        credential: 'console',
        body: json({ ...PAYMENT, amount: 99 }),
      },
      expectStatus: [409],
      hint: 'We expected 409 TXN_IDEMPOTENCY_MISMATCH. Run the payment step first so the reference already exists.',
      takeaway: (b) =>
        `Refused with ${errCode(b) ?? 'a conflict'}. The error details name the transaction that already owns the reference (${short(b?.error_detail?.details?.transaction_id)}). The rule: one reference, one request. Give every new payment a new reference.`,
    },
    {
      title: 'Refund the payment',
      explain: `The customer wants their money back. \`POST /refund-transaction/{id}\` creates a **new** transaction that runs the original backwards, from the shop back to @World, for the same amount.

The original is never edited or deleted. A ledger only ever adds new entries, so its history stays complete.`,
      concepts: ['refund'],
      request: {
        method: 'POST',
        path: '/refund-transaction/{{tut_payment}}',
        credential: 'console',
        body: json({ skip_queue: true, description: 'Customer changed their mind' }),
      },
      expectStatus: [201],
      capture: { tut_refund: 'transaction_id' },
      takeaway: (b) =>
        `Refund ${short(b.transaction_id)} moved ${money(b.precise_amount, b.precision, b.currency)} back: source is now the shop (${short(b.source)}). Jblink set its reference to "${b.reference}", the original id plus _refund, and parent_transaction points at the payment.`,
    },
    {
      title: 'Refund it again (this should fail)',
      explain: `Clicking "refund" twice must not pay the customer twice. **We expect 409 Conflict.**`,
      concepts: ['refund', 'idempotency'],
      request: {
        method: 'POST',
        path: '/refund-transaction/{{tut_payment}}',
        credential: 'console',
        body: json({ skip_queue: true, description: 'Oops, clicked twice' }),
      },
      expectStatus: [409],
      hint: 'We expected 409 TXN_ALREADY_REFUNDED. Run the "Refund the payment" step first.',
      takeaway: (b) => `Refused with ${errCode(b) ?? 'a conflict'}. A transaction can be refunded once. The shop's money is safe.`,
    },
    {
      title: "Check the shop's wallet",
      explain: `Two payments were attempted, one went through, it was refunded once, and two mistakes were refused. What is left?`,
      concepts: ['balance'],
      request: { method: 'GET', path: '/balances/{{tut_shop}}', credential: 'console' },
      expectStatus: [200],
      takeaway: (b) =>
        `The shop has ${money(b.balance, b.precision, b.currency)}: credit_balance ${b.credit_balance} (the one real payment) − debit_balance ${b.debit_balance} (the one refund). The retry, the mismatch and the double refund didn't change a single cent.`,
    },
  ],
};
