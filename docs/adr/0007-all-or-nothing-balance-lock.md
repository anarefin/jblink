# Balance locks are taken all or nothing in one script

Status: accepted, 2026-12-12. Replaces the Redisson `RedissonMultiLock` behind `BalanceLocker` (04 §2). Callers, key names and the `GEN_RESOURCE_LOCKED` path are unchanged.

## Context

Every balance write runs under a Redis lock on its balances, plus the version check in Postgres (04 §2, CG-1). Until now `RedissonBalanceLocker` took the locks with one `RedissonMultiLock` over the sorted keys. That had two problems:

- **Round trips.** `RedissonMultiLock` takes each key with its own Redis call and retries key by key. A coalesced batch of 1,000 transactions locks up to 2,000 balances, so one attempt could cost about 2,000 round trips, and a failed attempt as many again to undo.
- **It differs from the upstream ledger.** The upstream ledger's `lock_all` takes every key in one step and backs off with a capped random sleep (the hot-accounts spec, §4; see `docs/hot-accounts.md`). Its lock is a plain string holding a token, which an operator can read with `GET`.

The coalescing path had a related flaw (quirk 5 in the same spec). When the batch's lock wait timed out, the leader was applied again on the single path, which waited a second time. One failed try could hold the partition for two lock waits.

## Decision

1. **`RedisBalanceLocker`** (`ledger-queue/.../lock/`) implements `BalanceLocker`:
   - The keys are sorted, de-duplicated, with empties dropped. One random UUID token is used for all of them.
   - **Each attempt is one Lua script.** It runs `SET key token NX PX lease` on each key in order. If a key is already held, it deletes the keys it took in this attempt, in reverse order, and reports failure. Between attempts the caller holds nothing.
   - **Backoff.** After a failed attempt it sleeps a random time in `[1 ms, min(5 ms·2^attempt, 100 ms)]`, never past the wait's deadline (`ledger.transaction.lock-wait-timeout`, 3 s). A timeout returns `null`, which callers turn into `GEN_RESOURCE_LOCKED` as before.
   - **Errors.** A Redis error other than "held" is thrown.
   - **Release.** One script deletes each key only if it still holds this token. It runs uninterruptibly, so a cancelled request still releases, and it never throws. A key that is gone or owned by someone else is counted in `ledger.lock.release.lost.total`.
2. **Key names stay** `ledger:lock:balance:{id}` and `ledger:lock:balance:{id}:shard:{h}`. Their type changes from a Redisson hash to a string.
3. **Only balance locks change.** Leader and job locks (`ledger:lock:job:*`), partition leases, refund, inflight-action and reconciliation locks stay on Redisson `RLock`.
4. **Quirk 5 is fixed.** In `QueuedBatchApplier`, a batch whose lock wait times out throws the single path's `GEN_RESOURCE_LOCKED` instead of falling back, when it locked only the leader's own pair. The retry policy counts one contention after one wait. When the batch also locked other pairs' balances, the busy key may be a sibling's, so the leader falls back to the single path. Other batch failures still fall back as well.
5. **A lost reply never orphans keys.** The acquire script treats a key that already holds this token as taken (a resent script after a client timeout), and a failed or timed-out acquire gives back whatever the token holds before it returns.

## Consequences

- **Restart all instances together.** An old instance locks a balance key as a hash and a new one as a string. Neither can take a key the other holds:
  - the new script treats `WRONGTYPE`, and any existing key, as held;
  - Redisson's lock script hits `WRONGTYPE` on the string key and fails that request, so nothing is written.

  A mixed fleet therefore never writes a balance under a lock the other side holds. It does fail or wait more, though, so roll the change out with a full restart, not a rolling one. Stray hash keys expire with their old lease.
- **Multi-key scripts need standalone Redis or Sentinel** (ADR 0004). Redis Cluster would need every key of a call in one hash slot. That is already true of the delayed queue and the atomic-batch marks.
- A lock is a string holding its owner's token, so `GET ledger:lock:balance:<id>` shows who holds it, and `PTTL` shows how long is left.
- The `ledger.lock.wait{path=worker}` timer now also covers the batch path's wait.

## Considered Options

- **Keep `RedissonMultiLock`:** no code change, but the round trips grow with the batch size, and its retry order is not the upstream ledger's. Rejected.
- **`RedissonRedLock`:** deprecated by Redisson, and built for several independent Redis primaries, which we do not run. Rejected.
- **One `SET NX` call per key from Java:** this has the same semantics as the script, but costs one round trip per key per attempt. Rejected.
