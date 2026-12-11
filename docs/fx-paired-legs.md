# FX as paired single-currency legs

A usage pattern for currency conversion. **Jblink never converts currencies.** Every transaction
moves one amount in one currency between two balances of that currency. A conversion is therefore two
transactions, one per currency, recorded together in one atomic bulk request through per-currency
**position balances** `@fx-<CCY>`. The rate is something you decide and record. The ledger stores
it; it does not apply it.

Runnable demo: Postman folder **20 Patterns: clearing batch & FX** (`./gradlew apiTest -PapiFolder=20`).

## The two legs

A customer converts 100.00 USD into BDT at 110.50:

```
leg 1 (USD)   customer USD wallet ── 100.00 USD ──▶ @fx-USD      the desk takes the dollars
leg 2 (BDT)   @fx-BDT ──────────── 11050.00 BDT ──▶ customer BDT wallet   the desk pays out taka
```

```json
POST /transactions/bulk
{
  "atomic": true,
  "skip_queue": true,
  "transactions": [
    {
      "reference": "fx-7f3a-usd",
      "source": "bln_cust_usd", "destination": "@fx-USD",
      "amount": 100.00, "currency": "USD", "precision": 100,
      "meta_data": { "fx_deal": "fx-7f3a", "fx_pair": "USD/BDT", "fx_rate": "110.50",
                     "counter_leg_reference": "fx-7f3a-bdt" }
    },
    {
      "reference": "fx-7f3a-bdt",
      "source": "@fx-BDT", "destination": "bln_cust_bdt",
      "amount": 11050.00, "currency": "BDT", "precision": 100,
      "allow_overdraft": true,
      "meta_data": { "fx_deal": "fx-7f3a", "fx_pair": "USD/BDT", "fx_rate": "110.50",
                     "counter_leg_reference": "fx-7f3a-usd" }
    }
  ]
}
```

- **One currency per leg.** Each leg's balances are in that leg's currency; mixing them is refused
  with `TXN_VALIDATION_ERROR`. `@fx-USD` and `@fx-BDT` are indicator balances in the general ledger,
  created on first use with the leg's currency and precision.
- **You compute the counter amount.** 100.00 × 110.50 = 11050.00 is the caller's arithmetic,
  including the rounding rule and any spread or fee. Do it in decimal (never binary floating point)
  and send both amounts.
- **The rate goes in `meta_data`, as a string** (`"110.50"`), so it is stored exactly as quoted.
- **The counter leg is named by its reference.** Transaction ids are assigned by the server, so
  neither leg can know the other's id when the bulk is sent. Each leg stores the other's
  **reference** in `counter_leg_reference`; references are unique across the ledger, so this identifies the
  counter leg just as well (`GET /transactions/reference/fx-7f3a-bdt`). Both legs also get
  `parent_transaction` = the bulk's `batch_id`, so one filter returns the pair:

  ```json
  POST /transactions/filter
  { "filters": [ { "field": "parent_transaction", "operator": "eq", "value": "bulk_…" } ] }
  ```

## Both legs apply, or neither does

`atomic: true` makes the pair all-or-nothing. The items run in order; if leg 2 fails (say the BDT
position may not go negative and has no taka), the batch fails with leg 2's error, which names
`transactions[1]`, and leg 1, which was already applied, is **refunded** at once: a reversing
transaction moves the 100.00 USD from `@fx-USD` back to the customer, with reference
`<leg 1 id>_refund` and `parent_transaction` pointing at leg 1. When the response arrives, no balance
has changed. The applied leg and its refund stay in the history, as every correction does in a
ledger.

Send FX with `skip_queue: true`. The caller then gets the final answer, applied or rolled back, in
the response, which a quote shown to a customer needs. Queued atomic batches also work, but the
outcome arrives later through the worker; poll the legs by reference to see it.

Use a deal id in the references (`fx-<deal>-usd`, `fx-<deal>-bdt`). A retry with the same references
cannot book the deal twice: a bulk item whose reference is already used is refused with
`TXN_DUPLICATE_REFERENCE`.

## Position balances are the FX book

Each `@fx-<CCY>` balance is the desk's position in that currency:

| After the deal above | Balance | Meaning |
|---|---|---|
| `@fx-USD` | +100.00 USD | the desk holds (is long) 100 dollars it took from customers |
| `@fx-BDT` | −11050.00 BDT | the desk owes (is short) 11,050 taka it paid out |

Read the book with `GET /balances/indicator/@fx-USD/currency/USD` (and the same for every
currency). `credit_balance` and `debit_balance` are the gross bought and sold amounts;
`GET /balances/{id}/at?timestamp=…` gives the position at any past time, for an end-of-day report.
Valuing the book (profit and loss at today's rate) happens outside the ledger: it is a calculation
on these balances, not a transaction.

To let a position go short, set `allow_overdraft` (or an `overdraft_limit` that caps the short
position) on the leg that debits it, as above. Alternatively, pre-fund the position from treasury
(for example `@World → @fx-BDT` when taka arrive in the nostro account) and leave overdraft off, so
the funds check refuses any conversion the desk cannot cover. **Squaring the book**, that is,
settling with the counterparty bank, is just more single-currency transfers: USD out of `@fx-USD` to
the settlement account and BDT into `@fx-BDT`, again as one atomic bulk.

## Checklist

- Two legs, one currency each, one atomic bulk, `skip_queue: true`.
- Customer → `@fx-<from>` and `@fx-<to>` → customer.
- `meta_data` on both legs: `fx_rate` (string), `fx_pair`, a deal id, and `counter_leg_reference`.
- The counter amount and its rounding are computed by the caller; the engine does no conversion.
- `@fx-<CCY>` balances are the book: positive is long, negative is short.

See also the [clearing-batch pattern](clearing-batch-pattern.md).
