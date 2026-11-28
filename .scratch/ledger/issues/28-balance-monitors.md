# 28: Balance monitors, edge and level triggers, CAS test

**What to build:** An API consumer can attach a monitor to a balance, a condition such as "`balance` < 1000.00 at precision 100", and receive a `balance.monitor` webhook when it holds. An `edge` monitor (the default) fires once each time the condition turns from false to true; a `level` monitor fires on every balance change while the condition holds. Monitors are evaluated after each committed balance write through the outbox, and edge state is updated with a compare-and-swap so that concurrent or out-of-order evaluations never fire twice for one transition.

**Blocked by:** 07: Balances, 26: Webhooks via outbox with per-tenant signing

**Status:** ready-for-agent

- [ ] WHEN a client calls `POST /balance-monitors` with `{balance_id, condition: {field, operator, value, precision}, call_back_url, description, trigger}` THE SYSTEM SHALL store the monitor with a `mon_` ID, `precise_value = round(value × precision)`, `trigger` defaulting to `edge`, and respond 201 (05 §4, 01 §3.5).
- [ ] WHEN `field` is not one of the six balance fields, `operator` is not one of `> < >= <= = !=`, `trigger` is not `edge`/`level`, or the balance does not exist in the tenant THE SYSTEM SHALL reject with a 400 validation error, or 404 `BAL_NOT_FOUND` for the balance (02 §2.6, 06 §3).
- [ ] `GET /balance-monitors/{id}` (404 `BAL_MONITOR_NOT_FOUND`), `GET /balance-monitors`, `GET /balance-monitors/balances/{balance_id}`, `PUT /balance-monitors/{id}` (partial update, `description: ""` clears it, 200 `{message, precision_unchanged?}`) and `DELETE /balance-monitors/{id}` (200 `{message: "BalanceMonitor deleted successfully"}`) SHALL behave as 05 §4 describes; `call_back_url` is stored but never serialized in any response (01 §3.5).
- [ ] WHEN any balance write commits (sync, worker, coalesced batch, inflight commit or void) THE SYSTEM SHALL have written a `MONITOR_EVAL` outbox row per affected balance, carrying the balance values and `version` as of that write, and the relay SHALL evaluate that balance's monitors on a pool bounded at 32 (08 §3, 03 §4 step 9, 04 §9).
- [ ] Conditions SHALL be compared on exact integers (`balance.<field>` against `precise_value`), never floating point (08 §3, 10 §2).
- [ ] WHEN a `level` monitor's condition holds at evaluation THE SYSTEM SHALL write a `balance.monitor` webhook outbox row every time (08 §3).
- [ ] WHEN an `edge` monitor is evaluated THE SYSTEM SHALL update `condition_state` only if `state_version` is lower than the evaluated balance version, and SHALL fire only when that update succeeded and the state went from false to true; the CAS and the webhook outbox row SHALL commit in one DB transaction (08 §3).
- [ ] The webhook payload SHALL be the monitor (without `call_back_url`) plus the balance snapshot that triggered it, delivered to the tenant's webhook URL (08 §1, 08 §3).
- [ ] The monitors of a balance SHALL be cached under `monitors:{tenant}:{balanceId}` with a 5-minute TTL and evicted on monitor create, update and delete (08 §3, 07 §3).
- [ ] Tests: unit tests for every operator and `precise_value` rounding; the edge-trigger CAS test (phase 4 exit), where concurrent and out-of-order evaluations of the same monitor (an older balance version arriving after a newer one) fire exactly once per false→true transition and a true→false→true sequence fires twice; a level-trigger test; RLS isolation of `balance_monitors`; port Blnk's `balance_monitor_*_test.go` scenarios.
- [ ] Definition of done (10 §6) met: RLS isolation test for any new table, metrics/logs without PII, spec/OpenAPI updated if the API changed.
