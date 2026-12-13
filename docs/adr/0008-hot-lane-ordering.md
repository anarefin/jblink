# The hot lane does not keep order, and stays off by default

Status: accepted, 2026-12-13.

## Context

The hot lane moves a contended (source, destination, currency) pair from its source's partition to one shared stream. A transaction's lane is chosen before its row is inserted, from the pair's committed pending rows. A request that has not committed yet is not counted, so two concurrent requests of one pair can be saved on different lanes and applied out of order.

The proposed fix was a Redis counter of the saves in progress per pair and lane, added to the pending count.

## Decision

1. **We do not build the counter.**
   - **Money is safe without it.** Every posting runs under the balance locks, the version check and the database floor (CG-1). A reorder can change which of two competing debits is rejected. It cannot overspend or lose a posting. ADR 0002 already accepts this for retries.
   - **It would not restore the order we promise.** CG-4 is per source, but the hot lane moves one pair. Once A→B is hot, A→B and A→C run on two consumers with no order between them, whether or not requests race.
   - **Other causes remain.** A Redis error sends a new row to the normal lane while hot rows are waiting. The pair's state key can expire while hot rows are waiting.
   - **It fails in new ways.** A crash between the increment and the decrement leaves the count too high, and the pair cannot change lane. An expiry that repairs this brings the race back.
2. **The hot lane stays off by default and is experimental.** With one consumer per partition (D-4), the queued transactions of one pair never compete with each other, which is the problem the lane solves in the upstream ledger. Here the lane adds a second consumer that locks the same source. This follows from the design; it has not been measured.
3. **For hot accounts, use coalescing first, then sharded balances** (`docs/hot-balances.md`).

## Consequences

- With the hot lane off, CG-4 holds, apart from retries (ADR 0002).
- With it on, a source that has a hot pair has no strict order. The service logs a warning at start-up.
- A caller that needs one transfer applied before another must wait for the first to finish before it sends the second.

## If the lane is ever needed with order

- Move the whole **source** to the hot lane, not one pair, so a source has one consumer again.
- Check order in Postgres when a transaction is applied, for example with `CoalescingRepository.pendingOf`, and limit the wait so one stuck row cannot block the lane.

Measure first: run the hot load scenario with the lane off and on. If it gives no gain, remove the lane.
