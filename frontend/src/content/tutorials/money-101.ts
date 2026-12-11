import type { Tutorial } from './types';
import { errCode, json, money, short } from './helpers';

export const money101: Tutorial = {
  slug: 'money-101',
  title: 'Money 101: your first transfer',
  summary:
    'Create a ledger and two USD wallets, bring money in from @World, move some of it, and learn to read every number on a balance.',
  minutes: 5,
  level: 'Beginner',
  concepts: ['ledger', 'balance', 'world', 'double-entry', 'minor-units', 'precision', 'overdraft'],
  related: [
    { href: '/ledgers', label: 'Ledgers' },
    { href: '/balances', label: 'Balances' },
    { href: '/transactions', label: 'Transactions' },
  ],
  steps: [
    {
      title: 'Create a ledger',
      explain: `A **ledger** is a named book that groups related wallets, like a folder. Nothing can hold money until it lives in a ledger, so we start by creating one.

We put \`{{run}}\` in the name. It is replaced with a unique number, so you can repeat this tutorial without clashing with earlier runs.`,
      concepts: ['ledger'],
      request: { method: 'POST', path: '/ledgers', credential: 'console', body: json({ name: 'Money 101 {{run}}' }) },
      expectStatus: [201],
      capture: { tut_ledger: 'ledger_id' },
      takeaway: (b) =>
        `The ledger "${b.name}" exists now. Its id is ${short(b.ledger_id)}. Ids carry a prefix that tells you what they are: ldg_ is a ledger, bln_ is a balance and txn_ is a transaction. We saved the id as {{tut_ledger}} for the next steps.`,
    },
    {
      title: "Create Alice's USD wallet",
      explain: `A **balance** is one wallet holding one currency. We ask for a USD balance in our new ledger.

\`precision: 100\` tells Jblink that 1 USD = 100 cents. Jblink stores every amount as a whole number of the smallest unit (**minor units**), so 10.50 USD is stored as \`1050\`. Whole numbers never produce rounding errors, unlike floating-point decimals.`,
      concepts: ['balance', 'precision', 'minor-units'],
      request: {
        method: 'POST',
        path: '/balances',
        credential: 'console',
        body: json({ ledger_id: '{{tut_ledger}}', currency: 'USD', precision: 100, meta_data: { owner: 'alice' } }),
      },
      expectStatus: [201],
      capture: { tut_alice: 'balance_id' },
      takeaway: (b) =>
        `Alice's wallet ${short(b.balance_id)} starts empty: balance ${b.balance}, credit_balance ${b.credit_balance}, debit_balance ${b.debit_balance}. The meta_data we sent (owner: alice) is stored with it. Metadata is free-form labels that Jblink keeps but never interprets.`,
    },
    {
      title: "Create Bob's USD wallet",
      explain: `Same again for Bob. A transfer needs a wallet the money leaves (the **source**) and a wallet it lands in (the **destination**).`,
      concepts: ['balance'],
      request: {
        method: 'POST',
        path: '/balances',
        credential: 'console',
        body: json({ ledger_id: '{{tut_ledger}}', currency: 'USD', precision: 100, meta_data: { owner: 'bob' } }),
      },
      expectStatus: [201],
      capture: { tut_bob: 'balance_id' },
      takeaway: (b) => `Bob's wallet ${short(b.balance_id)} is ready, also at ${money(b.balance, b.precision, b.currency)}.`,
    },
    {
      title: 'Fund Alice from @World',
      explain: `Money in a ledger can't appear from nowhere. Every transaction takes from one balance and gives to another (**double-entry**). So where does the first money come from?

\`@World\` is a special system balance that stands for "outside this ledger", such as a bank deposit or a card top-up. We move 1000 USD from \`@World\` to Alice.

- \`allow_overdraft: true\` lets @World go below zero. It has to, because it is giving away money it never received.
- \`skip_queue: true\` applies the transaction right away. Without it, Jblink queues the transaction and applies it a moment later in the background.
- \`reference\` is your own unique id for this payment. Jblink uses it to spot duplicates.`,
      concepts: ['world', 'double-entry', 'overdraft', 'reference'],
      request: {
        method: 'POST',
        path: '/transactions',
        credential: 'console',
        body: json({
          amount: 1000,
          precision: 100,
          currency: 'USD',
          reference: 'm101-fund-{{run}}',
          description: 'Initial deposit',
          source: '@World',
          destination: '{{tut_alice}}',
          allow_overdraft: true,
          skip_queue: true,
        }),
      },
      expectStatus: [201],
      capture: { tut_fund: 'transaction_id' },
      takeaway: (b) =>
        `Status ${b.status}: the money has moved. We sent amount ${b.amount}, and Jblink stored precise_amount ${b.precise_amount}, which is ${b.amount} × precision ${b.precision}, in cents. Look at "source": Jblink replaced "@World" with the real balance id ${short(b.source)}. The hash field is a fingerprint that chains this transaction to the previous one, so nobody can quietly change history.`,
    },
    {
      title: 'Transfer 250.00 from Alice to Bob',
      explain: `Now a normal transfer between two customers. We leave out \`allow_overdraft\`, so Jblink refuses the transfer if Alice does not have enough money.`,
      concepts: ['transaction'],
      request: {
        method: 'POST',
        path: '/transactions',
        credential: 'console',
        body: json({
          amount: 250,
          precision: 100,
          currency: 'USD',
          reference: 'm101-transfer-{{run}}',
          description: 'Alice pays Bob',
          source: '{{tut_alice}}',
          destination: '{{tut_bob}}',
          skip_queue: true,
        }),
      },
      expectStatus: [201],
      capture: { tut_transfer: 'transaction_id' },
      takeaway: (b) =>
        `${money(b.precise_amount, b.precision, b.currency)} moved from Alice to Bob (status ${b.status}). It is one transaction with two sides: Alice is debited (money out) and Bob is credited (money in) by exactly the same amount.`,
    },
    {
      title: 'Try to overspend (this should fail)',
      explain: `A deliberate mistake: Bob tries to send 5000.00 USD, but he only has 250.00. Without \`allow_overdraft\`, Jblink must refuse.

We **expect a 400** here. A ledger that says "no" is doing its job.`,
      concepts: ['overdraft'],
      request: {
        method: 'POST',
        path: '/transactions',
        credential: 'console',
        body: json({
          amount: 5000,
          precision: 100,
          currency: 'USD',
          reference: 'm101-overspend-{{run}}',
          description: 'Too much',
          source: '{{tut_bob}}',
          destination: '{{tut_alice}}',
          skip_queue: true,
        }),
      },
      expectStatus: [400],
      hint: 'We expected 400 TXN_INSUFFICIENT_FUNDS. If it succeeded, Bob had more money than we thought. Check that the earlier steps ran in this order.',
      takeaway: (b) =>
        `Refused with ${errCode(b) ?? 'an error'}: "${b?.error_detail?.message ?? b?.error}". Nothing moved and no balance changed. Errors always come with a stable code you can handle in your own code.`,
    },
    {
      title: "Read Alice's balance",
      explain: `Let's read the numbers. A balance carries three totals:

- \`credit_balance\`: everything that ever came **in**
- \`debit_balance\`: everything that ever went **out**
- \`balance\` = credit_balance − debit_balance, what is there now

All three are in **minor units** (cents). Divide by \`precision\` to get dollars.`,
      concepts: ['balance', 'minor-units', 'precision'],
      request: { method: 'GET', path: '/balances/{{tut_alice}}', credential: 'console' },
      expectStatus: [200],
      takeaway: (b) =>
        `Alice now has ${money(b.balance, b.precision, b.currency)} because she received ${money(b.credit_balance, b.precision, b.currency)} (credit_balance ${b.credit_balance}) and sent ${money(b.debit_balance, b.precision, b.currency)} (debit_balance ${b.debit_balance}): ${b.credit_balance} − ${b.debit_balance} = ${b.balance} cents. "version" ${b.version} counts how many times this balance changed. The failed overspend never touched it.`,
    },
    {
      title: "Read Bob's balance",
      explain: `Bob only ever received money, so his debit_balance should still be zero.`,
      concepts: ['balance'],
      request: { method: 'GET', path: '/balances/{{tut_bob}}', credential: 'console' },
      expectStatus: [200],
      takeaway: (b) =>
        `Bob has ${money(b.balance, b.precision, b.currency)}: credit_balance ${b.credit_balance}, debit_balance ${b.debit_balance}. Alice's 750.00 + Bob's 250.00 = the 1000.00 that came in from @World. Double-entry means the money always adds up.`,
    },
    {
      title: 'Look at @World',
      explain: `Finally the outside world. You can look up a balance by its **indicator** (a readable name such as \`@World\`) and currency instead of its id.`,
      concepts: ['world', 'indicator'],
      request: { method: 'GET', path: '/balances/indicator/@World/currency/USD', credential: 'console' },
      expectStatus: [200],
      takeaway: (b) =>
        `@World's balance is ${money(b.balance, b.precision, b.currency)}, which is negative. Every dollar that entered your ledger was debited from @World, so it records what the outside world has "lent" in: debit_balance ${b.debit_balance} vs credit_balance ${b.credit_balance}. The ledger has one shared @World in its general ledger, so this includes every deposit made so far, not just this tutorial's 1000.00. A negative @World is normal and correct.`,
    },
  ],
};
