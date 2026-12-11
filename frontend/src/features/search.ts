import type { FeatureSpec, FieldOption } from './types';

/**
 * Source of truth: ledger-web/.../controller/SearchController.java (POST /search/{collection},
 * POST /multi-search), SearchReindexController.java (POST/GET /search/reindex),
 * ledger-integration/.../search/SearchSchemas.java (collections and fields) and docker-compose.yaml
 * (JBLINK_TYPESENSE_DNS).
 */
const COLLECTIONS: FieldOption[] = [
  { value: 'transactions', label: 'transactions', help: 'Query by reference, description, source, destination, currency, status, transaction_id.' },
  { value: 'balances', label: 'balances', help: 'Query by indicator, currency, balance_id, ledger_id.' },
  { value: 'ledgers', label: 'ledgers', help: 'Query by name, ledger_id.' },
  { value: 'identities', label: 'identities', help: 'Query by first_name, last_name, email_address and other identity fields. Needs identities:read on an API key.' },
  { value: 'reconciliations', label: 'reconciliations', help: 'Query by reconciliation_id, upload_id, status. Needs reconciliation:read on an API key.' },
];

export const search: FeatureSpec = {
  slug: 'search',
  title: 'Search',
  group: 'Operations',
  icon: 'Search',
  tagline: 'Full-text search (needs the Typesense profile).',
  intro: `**Search** gives you fast, typo-tolerant, full-text lookup across ledgers, balances, transactions, identities and reconciliations. An example is "find every transaction whose reference or description mentions "invoice-42"". Jblink copies each record into **Typesense**, a search engine, as it is written, and these endpoints pass your query to it.

The query body is Typesense's own search syntax. \`q\` is the text to find (\`*\` = everything), and \`query_by\` lists the fields to look in. You can add \`filter_by\`, \`sort_by\`, \`per_page\` and \`page\`. Every result is limited to your own tenant automatically.

Search is **optional and off by default**. Without it, every endpoint here answers **503 \`SRCH_FAILED\`** ("search is not enabled"). If you enable it after data already exists, run **Start a reindex** once to copy the existing records in.`,
  diagram: `write a transaction ──► Postgres ──► (indexer) ──► Typesense
POST /search/transactions {q, query_by} ─────────────► Typesense ──► hits`,
  concepts: ['search', 'transaction', 'balance', 'ledger', 'identity', 'scope', 'filter', 'pagination'],
  folders: ['17'],
  related: ['transactions', 'reconciliation'],
  requires: {
    kind: 'search',
    message:
      'Search needs the Typesense container and a pointer to it. Start it with `docker compose --profile search up -d`. Then set `JBLINK_TYPESENSE_DNS=http://typesense:8108` for the ledger service, for example in `.env` or by exporting it before `docker compose up -d ledger`, and recreate the ledger container. Until then every call here returns 503 SRCH_FAILED.',
  },
  endpoints: [
    {
      id: 'search',
      title: 'Search a collection',
      method: 'POST',
      path: '/search/{collection}',
      summary: 'Runs one full-text query against one collection and returns Typesense\'s hits, found count and facets.',
      details: 'Jblink answers **201** for a successful search, which is unusual for a read. API keys need `search:read` (or `search:write`) plus read access to the collection, such as `transactions:read`.',
      successStatus: 201,
      tips: [
        'An unknown collection or a missing query_by is rejected by Typesense, and the error is passed through.',
        'A body that is not a JSON object is 400 SRCH_QUERY_INVALID.',
        'Without the search profile this answers 503 SRCH_FAILED.',
      ],
      fields: [
        { name: 'collection', label: 'Collection', in: 'path', kind: 'select', required: true, help: 'Which kind of record to search.', options: COLLECTIONS, example: 'transactions', default: 'transactions' },
        { name: 'q', label: 'Query', in: 'body', kind: 'text', required: true, help: 'The text to look for. * matches everything (useful with filter_by).', example: 'seed' },
        { name: 'query_by', label: 'Search in fields', in: 'body', kind: 'text', required: true, help: 'Comma-separated fields to match q against, e.g. reference,description. Must be string fields of the collection.', example: 'reference,description' },
        { name: 'filter_by', label: 'Filter', in: 'body', kind: 'text', help: 'A Typesense filter, e.g. currency:=USD && status:=APPLIED. Dates are Unix seconds.', example: 'currency:=USD', advanced: true },
        { name: 'sort_by', label: 'Sort', in: 'body', kind: 'text', help: 'e.g. created_at:desc.', example: 'created_at:desc', advanced: true },
        { name: 'per_page', label: 'Per page', in: 'body', kind: 'number', help: 'How many hits per page (Typesense default 10).', example: 5 },
        { name: 'page', label: 'Page', in: 'body', kind: 'number', help: 'Which page of hits, starting at 1.', example: 1, advanced: true },
      ],
    },
    {
      id: 'multi-search',
      title: 'Multi-search',
      method: 'POST',
      path: '/multi-search',
      summary: 'Runs several searches, possibly over different collections, in one request, and returns one result per search.',
      details: 'Handy for a global search box. Each entry in `searches` is a normal search body plus a `collection` key. This one answers **200**.',
      successStatus: 200,
      tips: ['An API key needs read access to every collection it names, or the whole call is 403.', 'An empty searches list is rejected.'],
      fields: [
        {
          name: 'searches',
          label: 'Searches',
          in: 'body',
          kind: 'json',
          required: true,
          help: 'A list of {collection, q, query_by, …}. Collections: transactions, balances, ledgers, identities, reconciliations.',
          example: [
            { collection: 'balances', q: '*', query_by: 'currency' },
            { collection: 'ledgers', q: 'Seed', query_by: 'name' },
          ],
        },
      ],
    },
    {
      id: 'reindex-start',
      title: 'Start a reindex',
      method: 'POST',
      path: '/search/reindex',
      summary: 'Re-copies every record of your tenant from Postgres into Typesense in the background.',
      details: 'Use it after turning search on, or if the index drifted. It answers **202** with `{message, progress}`. If a reindex is already running it answers **409** `SRCH_REINDEX_IN_PROGRESS` with that job\'s progress. With the platform key it reindexes every tenant.',
      successStatus: 202,
      fields: [
        { name: 'batch_size', label: 'Batch size', in: 'body', kind: 'number', help: 'How many records to copy per batch, 1–1000. Missing or invalid values fall back to 1000.', example: 500, advanced: true },
      ],
    },
    {
      id: 'reindex-progress',
      title: 'Reindex progress',
      method: 'GET',
      path: '/search/reindex',
      summary: 'Shows how far the latest reindex has got: status, records processed per collection, and errors.',
      successStatus: 200,
      tips: ['Before any reindex has run this is 404 SRCH_REINDEX_NOT_STARTED.'],
      fields: [],
    },
  ],
};
