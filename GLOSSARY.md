# Ledger

A single-tenant, double-entry ledger that records how value moves between balances. One deployment serves one business; serving another business means running another ledger with its own database (ADR 0005). It is a Jblink-compatible re-implementation, so its language follows Jblink's wherever Jblink is precise.

## Parties and containers

**Ledger**:
A named grouping of balances.
_Avoid_: Book, journal

**General Ledger**:
The one system ledger, which holds the indicator balances.
_Avoid_: System ledger, GL (in prose)

**Balance**:
A container of value in one currency and one precision, holding credit, debit and inflight sums.
_Avoid_: Account, wallet, pot

**Indicator**:
A human-readable alias such as `@World` that names a balance in the general ledger, unique per currency.
_Avoid_: Alias, system account

**Identity** (removed):
The person or organisation record a balance could belong to was removed by jledger ticket 05 (D-105.1), together with PII tokenization. Products own people and their personal data; never put PII in `meta_data` (Q8).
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
The client-chosen key that names a transfer and makes retries of it safe; unique across the whole ledger.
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

## Queued processing

See `docs/hot-accounts.md` for how these fit together.

**Partition**:
One of the Redis streams `ledger:q:txn:{1..N}` that queued transactions wait in, chosen by hashing the source balance ID; each has exactly one consumer in the cluster.
_Avoid_: Queue number, shard

**Pair**:
One source balance, one destination balance and one currency, the unit the hot lane tracks.
_Avoid_: Route, corridor

**Queue lane**:
Where a queued transaction waits: `normal` (its partition) or `hot` (the hot lane), chosen when it is accepted and saved in `meta_data.queue_lane`.
_Avoid_: Priority, queue type

**Hot lane**:
The single stream `ledger:q:txn:hot`, with one consumer in the cluster, that a pair moves to while it keeps failing to get its balance locks; off by default.
_Avoid_: Fast lane, priority queue, hot balance (that is sharding)

**Coalescing**:
Applying a leader and its waiting siblings under one lock and one database commit; the group is a batch.
_Avoid_: Bulk (that is `POST /transactions/bulk`), merging

**Leader**:
The queued transaction a worker picked up, which may bring its siblings into a batch.
_Avoid_: Master, head

**Sibling**:
Another waiting queued transaction, with the leader's pair, source or destination and currency, that is applied in the leader's batch.
_Avoid_: Child, peer

## Observation

**Snapshot**:
A daily copy of a balance's state, used to answer what the balance was at a past time.
_Avoid_: Checkpoint

**Monitor**:
A threshold rule on one balance field that records when its condition holds.
_Avoid_: Alert, trigger


**Reconciliation**:
Matching externally reported transactions against the ledger's transactions.
_Avoid_: Recon (in prose), matching

## Callers and access

**Caller identity**:
Which service sent a request, proven by the certificate it presented, not by a header or password it typed. The ledger records it as the actor in the audit trail and journal.
_Avoid_: User, tenant, API key

**mTLS** (mutual TLS):
A TLS connection where both sides show a certificate: the client checks the server's, as in any HTTPS call, and the server also checks the client's. A proxy in front of the ledger (Istio's Envoy sidecar in production, an Envoy container on port 8443 locally) does this check.
_Avoid_: Client auth, two-way SSL

**SPIFFE ID**:
The name of a service, written as a URI inside its certificate, such as `spiffe://jblink.local/gateway`. The ledger looks up this name to decide which roles the caller has.
_Avoid_: Principal (in prose), service account, client id

**XFCC** (`X-Forwarded-Client-Cert`):
The header the mTLS proxy adds to tell the ledger which certificate it verified. The ledger reads the SPIFFE ID of the closest hop from it, and believes it only when the request comes from a trusted proxy address.
_Avoid_: Identity header, gateway header

**Role**:
A named set of allowed operations given to a SPIFFE ID in `ledger.security.callers`: `poster` (create, commit and void transactions), `reader` (all reads), `ops_recon` (reconciliation and matching rules) and `admin` (everything, including `/admin/**`).
_Avoid_: Scope, permission, tenant admin
