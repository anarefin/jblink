# 30: Accounts and account-number generator

**What to build:** An API consumer can create an account (a bank-style number and bank name tied to an identity and a balance) either from an existing `balance_id` or from `ledger_id` + `identity_id` + `currency`, in which case a new balance is created for it. When no number is supplied and auto-generation is enabled, the ledger fetches a number and bank name from the configured external generator service. Account numbers are unique within a tenant, and accounts can be fetched with their balance, identity and ledger embedded, listed and filtered.

**Blocked by:** 07: Balances, 29: Identities with PII tokenization and KeyProvider, PII-in-logs check

**Status:** ready-for-agent

- [ ] WHEN `POST /accounts` carries a `balance_id` THE SYSTEM SHALL load that balance and copy its `ledger_id`, `identity_id` and `currency` onto the account, overriding the request, and respond 201 with an `acc_` account (08 §8, 05 §8).
- [ ] WHEN `POST /accounts` has no `balance_id` THE SYSTEM SHALL require `ledger_id`, `identity_id` and `currency`, create a new balance with them first (emitting `balance.created`), and SHALL NOT attempt any balance lookup (D-7, 08 §8).
- [ ] WHEN `name` is not given THE SYSTEM SHALL default it to the identity's `organization_name`, else `first_name + " " + last_name` (08 §8).
- [ ] WHEN `number` or `bank_name` is missing and `ledger.account-number-generation.enable-auto-generation=true` THE SYSTEM SHALL call the configured HTTP service (`.http-service.url`, `.timeout`, `.headers` including `Authorization`) and use its `{account_number, bank_name}`; WHEN that call fails or times out THE SYSTEM SHALL respond 500 `ACC_GENERATION_FAILED` and create nothing (08 §8, 09 §1).
- [ ] WHEN the number already exists in the caller's tenant THE SYSTEM SHALL respond 409 `ACC_DUPLICATE`; the same number in a different tenant SHALL be accepted (D-10, 02 §2.5).
- [ ] WHEN the request fails validation THE SYSTEM SHALL respond 400 with the legacy `errors` key; an unknown balance, identity or ledger SHALL give its not-found code (06 §1, 06 §3).
- [ ] `GET /accounts/{id}` SHALL embed the balance, identity and/or ledger when `include=balance,identity,ledger` is sent, and return 404 `ACC_NOT_FOUND` for an unknown or other-tenant ID; `GET /accounts` and `POST /accounts/filter` SHALL support pagination and the accounts field whitelist (05 §8, 05 §13).
- [ ] `GET /mocked-account` SHALL return 200 `{bank_name: "Blnk Bank", account_number}` with a random 10-digit number, under the `accounts` resource scope (05 §8, 07 §5).
- [ ] An account and any balance created for it SHALL be written in one DB transaction, so a failure leaves neither behind; the generator is called before that transaction opens, and generator request and response bodies are not logged.
- [ ] Tests: integration tests for both creation paths, name defaulting, tenant-scoped number uniqueness, include embedding, and RLS isolation of the accounts table; WireMock tests for the generator (success, error, timeout, `Authorization` header); contract tests against Blnk's account fixtures; port Blnk's `account_test.go` and account API test scenarios.
- [ ] Definition of done (10 §6) met: RLS isolation test for any new table, metrics/logs without PII, spec/OpenAPI updated if the API changed.
