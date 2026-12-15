import type { EndpointSpec, FeatureSpec, FieldSpec } from './types';
import type { EntityKind } from '@/lib/entities';

/**
 * Metadata: merge your own JSON into a ledger, balance or transaction.
 * Source of truth: src/main/java/com/jblink/ledger/web/controller/MetadataController.java,
 * dto/request/UpdateMetadataRequest.java, service/domain/MetadataEntities.java,
 * service/impl/MetadataServiceImpl.java.
 */

const metaField = (example: Record<string, unknown>): FieldSpec => ({
  name: 'meta_data',
  label: 'Metadata to merge',
  in: 'body',
  kind: 'json',
  required: true,
  help: 'A JSON object. Each key is added, or overwrites the key with the same name. Keys you leave out are kept as they are.',
  example,
});

const COMMON_TIPS = [
  'This is a merge, not a replace. To "remove" a key, set it to null; the key stays, with the value null.',
  'A body without meta_data is rejected with 400 GEN_MALFORMED_REQUEST.',
];

function forKind(
  id: string,
  kind: EntityKind,
  noun: string,
  example: string,
  meta: Record<string, unknown>,
  extraTips: string[] = [],
): EndpointSpec {
  return {
    id,
    title: `Merge metadata on a ${noun}`,
    method: 'POST',
    path: '/{entityId}/metadata',
    summary: `Merges your JSON into the ${noun}’s meta_data and returns the full merged result.`,
    successStatus: 200,
    tips: [...COMMON_TIPS, ...extraTips],
    fields: [
      {
        name: 'entityId',
        label: noun.charAt(0).toUpperCase() + noun.slice(1),
        in: 'path',
        kind: 'ref',
        ref: kind,
        required: true,
        help: `The ${noun} whose metadata you want to change. Jblink knows the type from the id prefix.`,
        example,
      },
      metaField(meta),
    ],
  };
}

/** GET /{collection}/{id}/metadata/history (jledger 06): MetadataHistoryController.java. */
function history(
  id: string,
  collection: string,
  kind: EntityKind,
  noun: string,
  example: string,
): EndpointSpec {
  return {
    id,
    title: `Metadata history of a ${noun}`,
    method: 'GET',
    path: `/${collection}/{id}/metadata/history`,
    summary: `Lists every change to the ${noun}’s meta_data, oldest first: who, when, the value before and after.`,
    details:
      'The database writes one entry for each metadata change, and entries can never be edited or deleted. `changed_by` names who made the change (the calling identity), or the database role for background work. Paged with `limit` (1–100, default 20) and `offset`.',
    successStatus: 200,
    tips: [
      `Needs the reader role. An unknown ${noun} is 404.`,
      'Merge some metadata above first, then come back here to see the change.',
    ],
    fields: [
      {
        name: 'id',
        label: noun.charAt(0).toUpperCase() + noun.slice(1),
        in: 'path',
        kind: 'ref',
        ref: kind,
        required: true,
        help: `The ${noun} whose metadata changes you want to see.`,
        example,
      },
      {
        name: 'limit',
        label: 'Limit',
        in: 'query',
        kind: 'number',
        help: 'How many entries per page, 1 to 100. Default 20.',
        example: 20,
        advanced: true,
      },
      {
        name: 'offset',
        label: 'Offset',
        in: 'query',
        kind: 'number',
        help: 'How many entries to skip, for the next page.',
        example: 0,
        advanced: true,
      },
    ],
  };
}

export const metadata: FeatureSpec = {
  slug: 'metadata',
  title: 'Metadata',
  group: 'Operations',
  icon: 'Tags',
  tagline: 'Attach your own JSON to any record.',
  intro: `**Metadata** (\`meta_data\`) is a free JSON object stored with a record. Jblink does not interpret it. Use it to keep your own information next to the money, such as a customer tier, an order number or the team that owns a ledger. You can then filter on it with paths like \`meta_data.tier\`.

You usually set metadata when you create a record. This page changes it later. There is a single endpoint, \`POST /{id}/metadata\`, and Jblink works out the record type from the id prefix: \`ldg_\` ledger, \`bln_\` balance, \`txn_\` transaction.

**No personal data.** Do not put PII (names, emails, phone numbers, addresses, national ids) in \`meta_data\`. Jblink stores no personal data; your product owns PII and can keep its own customer id here instead.

The update is a **merge**: keys you send are added or overwritten, and every other key stays. The answer is the full metadata after the merge.

Every change is also kept in a **history** that can never be edited: read it for a ledger, balance or transaction with \`GET /{ledgers|balances|transactions}/{id}/metadata/history\`.`,
  diagram: `before   {"owner": "alice"}
send     {"tier": "gold"}
after    {"owner": "alice", "tier": "gold"}`,
  concepts: ['meta-data', 'metadata-history', 'ledger', 'balance', 'transaction', 'filter'],
  folders: ['13'],
  related: ['balances', 'transactions', 'ledgers'],
  endpoints: [
    forKind('balance', 'balance', 'balance', '{{bal_alice}}', { tier: 'gold', kyc: 'passed' }, [
      'An unknown balance answers 404 META_ENTITY_NOT_FOUND.',
    ]),
    forKind('transaction', 'transaction', 'transaction', '{{txn_fund}}', { note: 'seeded' }, [
      'Execution flags that Jblink stores in transaction metadata (overdraft, inflight, atomic and queue keys) are silently dropped from your patch, so they cannot be changed here.',
    ]),
    forKind('ledger', 'ledger', 'ledger', '{{ledger_id}}', { region: 'us' }, [
      'The general ledger id general_ledger_id is not accepted here; it answers 400 META_UNSUPPORTED_ENTITY.',
    ]),
    history('ledger-history', 'ledgers', 'ledger', 'ledger', '{{ledger_id}}'),
    history('balance-history', 'balances', 'balance', 'balance', '{{bal_alice}}'),
    history('transaction-history', 'transactions', 'transaction', 'transaction', '{{txn_fund}}'),
    {
      id: 'any',
      title: 'Merge metadata on any id',
      method: 'POST',
      path: '/{entityId}/metadata',
      summary: 'The same call with a free-text id, for trying ids of other types or malformed ids.',
      details:
        'Only `ldg_`, `bln_` and `txn_` ids are supported (identities and `idt_` ids were removed). Every other prefix answers 400 META_UNSUPPORTED_ENTITY; an id that is not `prefix_value` answers 400 META_INVALID_ENTITY_ID.',
      successStatus: 200,
      exampleOutcome: {
        status: 400,
        code: 'META_UNSUPPORTED_ENTITY',
        why: 'the example id starts with zzz_, and metadata only exists on ledgers, balances and transactions.',
      },
      tips: COMMON_TIPS,
      fields: [
        {
          name: 'entityId',
          label: 'Record id',
          in: 'path',
          kind: 'text',
          required: true,
          help: 'Any id. Try zzz_123 to see the unsupported-type error.',
          example: 'zzz_{{run}}',
        },
        metaField({ a: 1 }),
      ],
    },
  ],
};
