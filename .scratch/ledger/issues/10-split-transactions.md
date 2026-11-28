# 10: Split transactions (multi-source / multi-destination)

**What to build:** A tenant can post a `skip_queue` transaction whose source or destination side is a list of distributions — percentages, fixed amounts and at most one `left` — and the service turns it into one leg per balance with references `<ref>_1`, `<ref>_2`, …. The split uses Blnk's exact algorithm, with deterministic tie-breaking, so the legs always add up to the total. Each leg is applied like a single sync transaction, with the same currency, precision, funds and locking rules, and the response tells the client each leg's transaction ID. Queued splits arrive with ticket 13; refund of a split with ticket 22.

**Blocked by:** 08: Sync transaction (`skip_queue`)

**Status:** done

- [ ] WHEN a request sends both `sources` and `destinations` THE SYSTEM SHALL reject with `TXN_VALIDATION_ERROR`; it SHALL also require `source` xor `sources` and `destination` xor `destinations` (SP-2, 05 §6.1).
- [ ] WHEN the same balance appears as the single side and as one of the split identifiers THE SYSTEM SHALL reject the request (SP-3, 05 §6.1).
- [ ] WHEN a distribution is negative, the percentages exceed 100 %, the fixed amounts exceed the total, or more than one identifier uses `left` THE SYSTEM SHALL reject with 400 `TXN_INVALID_DISTRIBUTION` (03 §5 steps 3–5, 8, 06 §3).
- [ ] THE SYSTEM SHALL compute the legs with the 03 §5 algorithm ported exactly: total 0 gives every identifier 0; a total of at most 1 minor unit goes wholly to the first distribution; fixed amounts use `precise_distribution` or `distribution × precision`; percentage shares below 1 minor unit become 0; the percentage rounding gap goes to the largest percentage share; `amountLeft = total − Σpercent` (Blnk's quirk, fixed amounts not subtracted) goes to `left`; any final difference goes to the largest result (03 §5).
- [ ] WHEN several shares tie for "largest" THE SYSTEM SHALL pick the first in request order, so the same input always gives the same legs (03 §5 tie-breaking).
- [ ] THE SYSTEM SHALL emit legs in the caller's order, emitting a repeated identifier once, each with a new `txn_` ID, `parent_transaction` = the original transaction ID and reference `<ref>_<n>` (1-based), and SHALL write each leg's `transaction_id` back into the response's `sources`/`destinations` entries (03 §5 step 10, 01 §3.4, 03 §1).
- [ ] WHEN a split is sent with `skip_queue: true` THE SYSTEM SHALL apply each leg in order as a sync transaction under its own locks and checks (ticket 08 rules, including `@indicator` identifiers), persist only the legs (no row carries the bare reference), drop a zero-amount leg silently without persisting it, and respond 201 with the original transaction in status APPLIED (03 §3 step 7, §3.1, §4 step 11). WHEN a leg fails THE SYSTEM SHALL return that leg's error, as Blnk does; atomic rollback belongs to ticket 23.
- [ ] WHEN a sync split is retried with the same reference THE SYSTEM SHALL answer 409 `TXN_DUPLICATE_REFERENCE` from the first leg's reference, since replay does not cover sync splits in v1 (03 §3.1).
- [ ] A jqwik property test SHALL show that for every valid input the leg amounts sum to the total (SP-1), that the result is deterministic for the same input, and that BAL-1 and BAL-2 hold on every balance after random split sequences (10 §4).
- [ ] Unit tests SHALL port the split cases from Blnk's `model/transaction_test.go`, `model/transaction_split_attribution_test.go` and `model/mutation_killers_test.go`, and an integration test SHALL post percentage, fixed and `left` splits on both the source and destination side and check every balance (10 §4).
- [ ] Definition of done (10 §6) met: RLS isolation test for any new table, metrics/logs without PII, spec/OpenAPI updated if the API changed.
