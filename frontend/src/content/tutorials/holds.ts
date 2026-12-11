import type { Tutorial } from './types';
import { errCode, json, money, short } from './helpers';

export const holds: Tutorial = {
  slug: 'holds',
  title: 'Holds: reserve now, settle later',
  summary:
    'Put 200.00 on hold like a hotel or card pre-authorisation, capture only 50.00 of it, release the rest, and watch inflight_balance move.',
  minutes: 6,
  level: 'Beginner',
  concepts: ['inflight', 'hold', 'commit', 'void', 'balance'],
  related: [
    { href: '/holds', label: 'Holds (inflight)' },
    { href: '/transactions', label: 'Transactions' },
    { href: '/balances', label: 'Balances' },
  ],
  steps: [
    {
      title: 'Create a ledger',
      explain: `Every tutorial builds its own data, so it never depends on anything else. First, a ledger to keep our wallets in.`,
      concepts: ['ledger'],
      request: { method: 'POST', path: '/ledgers', credential: 'console', body: json({ name: 'Holds tutorial {{run}}' }) },
      expectStatus: [201],
      capture: { tut_ledger: 'ledger_id' },
      takeaway: (b) => `Ledger "${b.name}" created (${short(b.ledger_id)}).`,
    },
    {
      title: "Create the guest's wallet",
      explain: `Our story: a hotel guest checks in and the hotel reserves money on the guest's wallet. This is the guest's USD wallet.`,
      concepts: ['balance'],
      request: {
        method: 'POST',
        path: '/balances',
        credential: 'console',
        body: json({ ledger_id: '{{tut_ledger}}', currency: 'USD', precision: 100, meta_data: { owner: 'guest' } }),
      },
      expectStatus: [201],
      capture: { tut_guest: 'balance_id' },
      takeaway: (b) => `Guest wallet ${short(b.balance_id)} created with ${money(b.balance, b.precision, b.currency)}.`,
    },
    {
      title: "Create the hotel's wallet",
      explain: `And the hotel's wallet, where money lands once a hold is captured.`,
      concepts: ['balance'],
      request: {
        method: 'POST',
        path: '/balances',
        credential: 'console',
        body: json({ ledger_id: '{{tut_ledger}}', currency: 'USD', precision: 100, meta_data: { owner: 'hotel' } }),
      },
      expectStatus: [201],
      capture: { tut_hotel: 'balance_id' },
      takeaway: (b) => `Hotel wallet ${short(b.balance_id)} created.`,
    },
    {
      title: 'Give the guest 500.00',
      explain: `The guest needs money first. We bring 500.00 USD in from \`@World\`, the balance that stands for "outside the ledger" and is allowed to go negative (\`allow_overdraft\`).`,
      concepts: ['world'],
      request: {
        method: 'POST',
        path: '/transactions',
        credential: 'console',
        body: json({
          amount: 500,
          precision: 100,
          currency: 'USD',
          reference: 'holds-fund-{{run}}',
          description: 'Top up',
          source: '@World',
          destination: '{{tut_guest}}',
          allow_overdraft: true,
          skip_queue: true,
        }),
      },
      expectStatus: [201],
      takeaway: (b) => `${money(b.precise_amount, b.precision, b.currency)} landed on the guest's wallet (status ${b.status}).`,
    },
    {
      title: 'Place a 200.00 hold',
      explain: `A **hold** (Jblink calls it an **inflight** transaction) reserves money without moving it yet. The money is promised to the hotel, but the final amount isn't known until check-out.

\`inflight: true\` creates the hold. \`inflight_expiry_date\` is when an unused hold is released automatically.`,
      concepts: ['inflight', 'hold'],
      request: {
        method: 'POST',
        path: '/transactions',
        credential: 'console',
        body: json({
          amount: 200,
          precision: 100,
          currency: 'USD',
          reference: 'holds-hold-{{run}}',
          description: 'Room deposit',
          source: '{{tut_guest}}',
          destination: '{{tut_hotel}}',
          inflight: true,
          skip_queue: true,
          inflight_expiry_date: '2030-01-01T00:00:00Z',
        }),
      },
      expectStatus: [201],
      capture: { tut_hold: 'transaction_id' },
      takeaway: (b) =>
        `Status ${b.status}: ${money(b.precise_amount, b.precision, b.currency)} is reserved, not moved. We saved the hold id ${short(b.transaction_id)} as {{tut_hold}}. Later steps either commit it (capture the money) or void it (release it).`,
    },
    {
      title: "Check the guest's wallet during the hold",
      explain: `How does a hold show up? Look at two fields:

- \`balance\`: settled money. A hold doesn't change it.
- \`inflight_balance\`: the money that is reserved but not settled yet. Money held **out** shows as a negative number.

The money the guest can still spend is roughly \`balance + inflight_balance\`.`,
      concepts: ['inflight', 'balance'],
      request: { method: 'GET', path: '/balances/{{tut_guest}}', credential: 'console' },
      expectStatus: [200],
      takeaway: (b) =>
        `balance is still ${money(b.balance, b.precision, b.currency)}, but inflight_balance is ${money(b.inflight_balance, b.precision, b.currency)} (inflight_debit_balance ${b.inflight_debit_balance}). So the guest has ${money(Number(b.balance) + Number(b.inflight_balance), b.precision, b.currency)} free to spend, and the other ${money(-Number(b.inflight_balance), b.precision, b.currency)} is promised to the hotel.`,
    },
    {
      title: 'Commit 50.00 (partial capture)',
      explain: `At check-out the bill is only 50.00. We **commit** part of the hold. That creates a new, real transaction for 50.00 that is a child of the hold. The other 150.00 stays reserved.

The call is \`PUT /transactions/inflight/{id}\` with \`status: "commit"\` and an \`amount\`. Leave the amount out to commit everything.`,
      concepts: ['commit', 'inflight'],
      request: {
        method: 'PUT',
        path: '/transactions/inflight/{{tut_hold}}',
        credential: 'console',
        body: json({ status: 'commit', amount: 50, skip_queue: true, reference: 'holds-commit-{{run}}' }),
      },
      expectStatus: [200],
      takeaway: (b) =>
        `A new transaction ${short(b.transaction_id)} with status ${b.status} moved ${money(b.precise_amount, b.precision, b.currency)} to the hotel. Its parent_transaction is the hold (${short(b.parent_transaction)}), so you can always trace a capture back to its reservation.`,
    },
    {
      title: 'Void the remaining 150.00',
      explain: `The guest is gone, so we release what is left of the hold. **Void** gives the reserved money back to the source. The guest never actually lost it.`,
      concepts: ['void', 'inflight'],
      request: {
        method: 'PUT',
        path: '/transactions/inflight/{{tut_hold}}',
        credential: 'console',
        body: json({ status: 'void', skip_queue: true, reference: 'holds-void-{{run}}' }),
      },
      expectStatus: [200],
      takeaway: (b) =>
        `Status ${b.status}: ${money(b.precise_amount, b.precision, b.currency)} was released. Jblink worked out the remainder itself: 200.00 held − 50.00 committed = 150.00.`,
    },
    {
      title: 'Try to commit the voided hold (this should fail)',
      explain: `A deliberate mistake: try to capture another 10.00 from a hold that is already voided. A finished hold must stay finished, or money could be charged twice. **We expect 409 Conflict.**`,
      concepts: ['void'],
      request: {
        method: 'PUT',
        path: '/transactions/inflight/{{tut_hold}}',
        credential: 'console',
        body: json({ status: 'commit', amount: 10, skip_queue: true, reference: 'holds-late-commit-{{run}}' }),
      },
      expectStatus: [409],
      hint: 'We expected 409 TXN_ALREADY_VOIDED. Run the "Void the remaining 150.00" step first.',
      takeaway: (b) =>
        `Refused with ${errCode(b) ?? 'a conflict'}. 409 means "your request clashes with the current state". Here, the hold is already closed.`,
    },
    {
      title: "Check the guest's wallet again",
      explain: `With the hold settled, the inflight numbers should be back to zero, and only the 50.00 that was committed has left the wallet.`,
      concepts: ['balance', 'inflight'],
      request: { method: 'GET', path: '/balances/{{tut_guest}}', credential: 'console' },
      expectStatus: [200],
      takeaway: (b) =>
        `The guest now has ${money(b.balance, b.precision, b.currency)} (credit ${b.credit_balance} − debit ${b.debit_balance}) and inflight_balance ${b.inflight_balance}. Only the committed 50.00 left the wallet. The voided 150.00 came straight back.`,
    },
    {
      title: "Check the hotel's wallet",
      explain: `The hotel should have received exactly the committed amount and nothing from the voided part.`,
      concepts: ['balance'],
      request: { method: 'GET', path: '/balances/{{tut_hotel}}', credential: 'console' },
      expectStatus: [200],
      takeaway: (b) =>
        `The hotel holds ${money(b.balance, b.precision, b.currency)}, the 50.00 capture. Hold, partial commit, void: that is how card pre-authorisations, ride-hailing fares and hotel deposits work.`,
    },
  ],
};
