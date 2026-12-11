# 13: CDC profile: Debezium outbox router to Kafka

**What to build:** A developer can run `docker compose --profile cdc up` and watch every `ledger_events` row arrive on Kafka through Debezium's Outbox Event Router, with no extra writes from the app. Killing Kafka or Debezium never loses an event: the pull feed stays intact and CDC catches up. This closes Phase 3 (source: Q13, Phase 3 items 4–5 and gate).

**Blocked by:** 10: `ledger_events` log, transaction events, pull feed and Events page

**Status:** ready-for-agent

- [ ] Compose profile `cdc` adds Kafka (KRaft, single node) and Debezium (Server or Kafka Connect) configured with the Outbox Event Router on `ledger.ledger_events`. The topic is either `jblink.events.<tenant>` or one topic keyed by `tenant_id`; the choice is recorded as a D-number.
- [ ] Postgres runs with `wal_level=logical`. A migration plus the Postgres init script create a dedicated replication role and a publication limited to `ledger_events`.
- [ ] Docs state that the CDC role bypasses RLS, so consumers must filter on `tenant_id`, and that consumers must dedupe on `event_id`.
- [ ] The default compose (without `cdc`) is unchanged in behaviour and start-up time.
- [ ] Tests: a Testcontainers IT (Postgres + Kafka + Debezium) posts transactions and asserts each `event_id` is received, and processed exactly once by a deduping test consumer.
- [ ] **Phase 3 gate:** a chaos IT kills Kafka, then Debezium, mid-traffic. The `GET /events` feed stays gap-free throughout, and after restart every event reaches Kafka with none lost.
- [ ] README / run-and-test guide explain how to run the profile and read the topic; CHANGELOG line.
- [ ] `./gradlew build` green (the CDC IT may live in the CI profile from ticket 08 if too slow for the default build).
