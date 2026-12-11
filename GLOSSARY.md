# Ledger

A multi-tenant, double-entry ledger that records how value moves between balances. It is a Jblink-compatible re-implementation, so its language follows Jblink's wherever Jblink is precise.

## Parties and containers

**Tenant**:
An isolated customer of the platform; every record belongs to exactly one tenant.
_Avoid_: Organisation, workspace, client

**Ledger**:
A named grouping of balances within a tenant.
_Avoid_: Book, journal

**General Ledger**:
The one system ledger each tenant has, which holds the indicator balances.
_Avoid_: System ledger, GL (in prose)

**Balance**:
A container of value in one currency and one precision, holding credit, debit and inflight sums.
_Avoid_: Account, wallet, pot

**Indicator**:
A human-readable alias such as `@World` that names a balance in the general ledger, unique per tenant and currency.
_Avoid_: Alias, system account

**Identity**:
A person or organisation that balances can belong to.
_Avoid_: Customer, user, party

**Account** (removed):
The external bank-account record (bank name and number) linked to one balance was removed by jledger ticket 04 (D-104.2). Never use the word as a synonym for a balance.
_Avoid_: Balance, wallet

## Money

**Precise amount**:
An amount as an integer count of minor units.
_Avoid_: Raw amount, cents

**Precision**:
The scale factor between an amount and its precise amount, such as 100 for cents; not a count of decimal places.
_Avoid_: Decimals, scale

## Movements

**Transfer**:
A single business intent named by one client reference, made up of one or more transactions.
_Avoid_: Payment, transaction (for the intent)

**Transaction**:
One immutable record that moves a precise amount from a source balance to a destination balance.
_Avoid_: Entry, posting, transfer (for the row)

**Reference**:
The client-chosen key that names a transfer and makes retries of it safe; unique per tenant.
_Avoid_: Idempotency key, external ID

**Source** / **Destination**:
The balance a transaction debits and the balance it credits.
_Avoid_: From/to, payer/payee

**Leg**:
One transaction produced by splitting a transfer across several sources or several destinations.
_Avoid_: Split, part

**Queue copy**:
The transaction a worker writes to record the outcome of a queued transfer; its reference is the transfer's reference with `_q`.
_Avoid_: Child, applied copy

**Hold**:
An inflight transaction: funds reserved now and later committed or voided.
_Avoid_: Authorisation, pending, reservation

**Commit** / **Void**:
Settling all or part of a hold, or releasing what remains of it.
_Avoid_: Capture, cancel, release

**Refund**:
A transaction that reverses an earlier one by swapping its source and destination.
_Avoid_: Reversal, chargeback

## Observation

**Snapshot**:
A daily copy of a balance's state, used to answer what the balance was at a past time.
_Avoid_: Checkpoint

**Monitor**:
A threshold rule on one balance field that notifies the tenant when it holds.
_Avoid_: Alert, trigger

**Hook**:
A tenant-registered HTTP callback that runs before or after a transaction.
_Avoid_: Webhook (that is the tenant's event feed), callback

**Lineage**:
The record of which funding provider's money sits in a balance.
_Avoid_: Provenance, fund tracking

**Reconciliation**:
Matching externally reported transactions against the ledger's transactions.
_Avoid_: Recon (in prose), matching
