import type { FeatureSpec } from './types';

/**
 * Events: the ledger_events pull feed (jledger ticket 10, D-110.1), the replacement for webhooks.
 * Source of truth: src/main/java/com/jblink/ledger/web/controller/EventController.java,
 * service/impl/LedgerEventLog.java (seq allocation), service/impl/TransactionSnapshots.java
 * (payload.data of a transaction event), V110.1__ledger_events.sql.
 */
export const events: FeatureSpec = {
  slug: 'events',
  title: 'Events',
  group: 'Operations',
  icon: 'Radio',
  tagline: 'Read everything that happened, in order, by polling with a cursor.',
  intro: `Jblink keeps an **event log**: every change it makes leaves one event, such as \`transaction.applied\` when money moves, \`ledger.created\` or \`balance.created\`. The event is written in the **same database transaction** as the change, so an event exists if and only if the change happened. A failed or rolled-back posting leaves no event. Events never change and are never deleted. Their \`payload\` is a snapshot taken at that moment: \`payload.data\` is the transaction, ledger, balance, bulk batch or monitor exactly as it was saved, even if its metadata is updated later.

Jblink does not push events to you (there are no webhooks). **You pull them**: call \`GET /events?after=<cursor>\` and Jblink answers with the events that came after your cursor, oldest first, plus a \`next_cursor\`.

Every event has a **seq**: 1, 2, 3, … for the whole ledger, with no gaps and no duplicates, in the order the changes were committed. Jblink gives the seq a moment after the change commits, so postings never wait for each other to number their events, and \`GET /events\` always includes every change committed before your request. Your cursor is simply the last seq you handled. Start at 0. Save \`next_cursor\` after you process a page, and pass it as \`after\` next time. When a page comes back empty, nothing new has happened: wait a little and ask again with the same cursor. Deduplicate on \`event_id\` if your consumer can process a page twice.

Use the **Cursor polling** tab to try it step by step. It needs the \`reader\` role, which the console has.`,
  diagram: `your app                         Jblink
cursor = 0 ───► GET /events?after=0 ───► events 1..20, next_cursor 20
   save 20 ◄─────────────────────────────┘
cursor = 20 ──► GET /events?after=20 ──► events 21..23, next_cursor 23
cursor = 23 ──► GET /events?after=23 ──► [] (nothing new), next_cursor 23
              … wait, then ask again with 23`,
  concepts: ['event-log', 'cursor', 'role'],
  folders: ['22'],
  related: ['transactions', 'metadata', 'system'],
  panel: 'events-feed',
  endpoints: [
    {
      id: 'feed',
      title: 'Read the event feed',
      method: 'GET',
      path: '/events',
      summary: 'Returns your events with seq greater than `after`, oldest first, plus `next_cursor` for the next call.',
      details:
        '`after` is your cursor (default 0, the start of the log). `limit` is 1 to 100 (default 20). `type` keeps only one event type, for example `transaction.applied`. `next_cursor` is the seq of the last event returned, or your `after` when nothing is new.',
      successStatus: 200,
      tips: [
        'Needs the reader role (the console has it).',
        'A limit above 100, a negative after or a non-number is 400 GEN_VALIDATION_ERROR.',
        'Post a transaction on the Transactions page, then come back and fetch again: its transaction.applied event is there.',
      ],
      fields: [
        {
          name: 'after',
          label: 'After (cursor)',
          in: 'query',
          kind: 'number',
          help: 'The last seq you have already handled. 0 reads from the start.',
          example: 0,
        },
        {
          name: 'limit',
          label: 'Limit',
          in: 'query',
          kind: 'number',
          help: 'How many events per page, 1 to 100. Default 20.',
          example: 20,
          advanced: true,
        },
        {
          name: 'type',
          label: 'Event type',
          in: 'query',
          kind: 'select',
          help: 'Only events of this type. Leave empty for all.',
          options: [
            { value: 'transaction.applied', label: 'transaction.applied', help: 'Money moved.' },
            { value: 'transaction.queued', label: 'transaction.queued', help: 'A transaction was accepted for the queue.' },
            { value: 'transaction.inflight', label: 'transaction.inflight', help: 'A hold was placed.' },
            { value: 'transaction.void', label: 'transaction.void', help: 'A hold was voided (released).' },
            { value: 'transaction.rejected', label: 'transaction.rejected', help: 'The queue worker refused a queued transaction.' },
            { value: 'ledger.created', label: 'ledger.created' },
            { value: 'balance.created', label: 'balance.created' },
            { value: 'bulk_transaction.applied', label: 'bulk_transaction.applied', help: 'An async bulk batch finished.' },
            { value: 'bulk_transaction.failed', label: 'bulk_transaction.failed', help: 'An async or atomic bulk batch failed.' },
            { value: 'balance.monitor', label: 'balance.monitor', help: 'A balance monitor fired.' },
          ],
          example: 'transaction.applied',
          advanced: true,
        },
      ],
    },
  ],
};
