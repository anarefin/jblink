# 16: Clearing-batch and FX paired-legs patterns

**What to build:** Two documented and runnable usage patterns for product teams, built only on existing engine features. First, a salary/disbursement run that debits the source once per chunk into a `@clearing-<run>` balance and then fans out with bulk. Second, FX as an atomic bulk of two single-currency legs through `@fx-<CCY>` position balances, with the rate in metadata. The engine does no currency conversion (source: Q10, Q12, Phase 4 item 5, Phase 5 item 5).

**Blocked by:** 01: Changelog, migration guide, kept drift and null dates

**Status:** ready-for-agent

- [ ] `docs/clearing-batch-pattern.md` explains the salary-run flow (chunking, `@clearing-<run>` indicator, bulk fan-out, how failures and retries stay idempotent through references) and how it uses the existing coalescing and hot-pair lane.
- [ ] A Postman scenario runs a salary batch end to end and asserts the source is debited once per chunk, every recipient is credited, and `@clearing-<run>` ends at zero.
- [ ] `docs/fx-paired-legs.md` explains paired legs: debit USD into `@fx-USD`, credit BDT out of `@fx-BDT`, in one atomic bulk with the rate and the counter-leg ID in `meta_data`, and how position balances show the FX book.
- [ ] A Postman scenario posts an FX conversion as an atomic bulk and asserts both legs apply, or neither does (force one leg to fail).
- [ ] Both docs are linked from the README / documentation index, and the frontend glossary mentions both patterns.
- [ ] Newman + coverage green; docs drift build green.
