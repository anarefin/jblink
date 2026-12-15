import type { FeatureSpec, FieldSpec } from './types';

/**
 * Source of truth: src/main/java/com/jblink/ledger/web/controller/ReconciliationController.java, dto/request/
 * MatchingRuleRequest.java, StartReconciliationRequest.java, InstantReconciliationRequest.java,
 * UploadUrlRequest.java, src/main/java/com/jblink/ledger/service/domain/MatchingRuleValidator.java (fields, operators,
 * drift), ReconciliationProperties.STRATEGIES and ReconCandidateRepository (grouping keys).
 */
const STRATEGY_OPTIONS = [
  { value: 'one_to_one', label: 'one_to_one — one bank line ↔ one transaction', help: 'The usual choice. Each external line is matched to the first applied ledger transaction the rules accept.' },
  { value: 'one_to_many', label: 'one_to_many — one bank line ↔ many transactions', help: 'One external line (e.g. a daily payout) matches a group of ledger transactions whose sum fits. Needs grouping_criteria.' },
  { value: 'many_to_one', label: 'many_to_one — many bank lines ↔ one transaction', help: 'A group of external lines matches one ledger transaction. Needs grouping_criteria.' },
];

const RULE_FIELDS: FieldSpec[] = [
  { name: 'name', label: 'Name', in: 'body', kind: 'text', required: true, help: 'A label for the rule. Blank is 400 RECON_RULE_INVALID.', example: 'Amount + reference {{run}}' },
  { name: 'description', label: 'Description', in: 'body', kind: 'text', help: 'Optional note explaining what the rule checks.', example: '1% amount drift, exact reference' },
  {
    name: 'criteria',
    label: 'Criteria',
    in: 'body',
    kind: 'json',
    required: true,
    help: 'A list of {field, operator, value?, pattern?, allowable_drift?}. A pair matches only if every criterion passes. field is amount, date, description, reference or currency. operator is equals, greater_than, less_than or contains. allowable_drift is a fraction 0–1 for amount (0.01 = 1%), seconds for date, or a similarity percentage 0–100 for contains.',
    example: [
      { field: 'amount', operator: 'equals', allowable_drift: 0.01 },
      { field: 'reference', operator: 'equals' },
    ],
  },
];

const RUN_OPTIONS = (strategyRequired: boolean): FieldSpec[] => [
  {
    name: 'strategy',
    label: 'Strategy',
    in: 'body',
    kind: 'select',
    required: strategyRequired,
    help: strategyRequired
      ? 'How lines are paired. Most statements use one_to_one. An unknown value is 400 GEN_VALIDATION_ERROR.'
      : 'How lines are paired. Leave it empty to use the server default (one_to_one).',
    example: 'one_to_one',
    options: STRATEGY_OPTIONS,
  },
  {
    name: 'matching_rule_ids',
    label: 'Matching rules',
    in: 'body',
    kind: 'tags',
    required: true,
    help: 'One or more rule ids (rule_…), comma-separated. Create a rule first with "Create a matching rule". An empty list is 400 RECON_MATCHING_RULES_REQUIRED.',
    example: ['{{rule_id}}'],
  },
  {
    name: 'grouping_criteria',
    label: 'Grouping',
    in: 'body',
    kind: 'text',
    help: 'Required for one_to_many and many_to_one, and ignored for one_to_one. For one_to_many, use a ledger transaction field: reference, source, destination, currency, description, status, transaction_id, parent_transaction, created_at, effective_date or meta_data.<key>. For many_to_one, use an external field: id, amount, reference, currency, description, date or source.',
    example: 'reference',
    advanced: true,
  },
  {
    name: 'dry_run',
    label: 'Dry run',
    in: 'body',
    kind: 'boolean',
    help: 'true = record matches and counts but do not stamp the matched ledger transactions\' metadata. A safe way to try a rule.',
    example: true,
  },
];

export const reconciliation: FeatureSpec = {
  slug: 'reconciliation',
  title: 'Reconciliation',
  group: 'Operations',
  icon: 'Scale',
  tagline: 'Match bank statements against ledger transactions.',
  intro: `**Reconciliation** answers the question "does my ledger agree with the bank?". You give Jblink a list of **external transactions** (lines from a bank or card statement), and it tries to pair each one with a ledger transaction. The result tells you how many matched and how many did not.

The pairing is decided by **matching rules**. A rule is a list of criteria, such as "amount equal within 1%" and "reference equal". Create a rule first, because every run needs at least one.

There are two ways to run. **Upload then start**: upload a CSV statement to get an \`upload_id\`, then call **Start reconciliation**. **Instant**: send the external transactions inline in JSON. Either way you get a \`reconciliation_id\`. The run happens in the background, so poll **Get a reconciliation** until \`status\` is \`completed\`. A ready-made statement is at \`/samples/recon-statement.csv\`. Download it, then pick it in the upload form.`,
  diagram: `1. POST /reconciliation/matching-rules        → rule_…
2. POST /reconciliation/upload (CSV)           → upload_…
3. POST /reconciliation/start  {upload_id, strategy, matching_rule_ids}
                                               → recon_…   (runs in background)
   — or — POST /reconciliation/start-instant {external_transactions, …} → recon_…
4. GET  /reconciliation/{recon_…}             → status, matched / unmatched counts`,
  concepts: ['reconciliation', 'matching-rule', 'transaction', 'reference', 'amount', 'dry-run', 'meta-data'],
  folders: ['16'],
  related: ['transactions'],
  endpoints: [
    {
      id: 'create-rule',
      title: 'Create a matching rule',
      method: 'POST',
      path: '/reconciliation/matching-rules',
      summary: 'Saves a reusable set of criteria that decides when a bank line and a ledger transaction are "the same".',
      successStatus: 201,
      tips: [
        'An empty criteria list, an unknown field or an unknown operator is 400 RECON_RULE_INVALID.',
        'Runs take a snapshot of their rules, so editing a rule later does not change finished runs.',
      ],
      fields: RULE_FIELDS,
    },
    {
      id: 'update-rule',
      title: 'Update a matching rule',
      method: 'PUT',
      path: '/reconciliation/matching-rules/{id}',
      summary: 'Replaces a rule\'s name, description and criteria.',
      successStatus: 200,
      tips: ['An unknown id is 404 RECON_RULE_NOT_FOUND.', 'There is no endpoint to list or fetch rules, so keep the rule_… id from the create response.'],
      fields: [
        { name: 'id', label: 'Matching rule', in: 'path', kind: 'ref', ref: 'rule', required: true, help: 'The rule id (starts with rule_).', example: '{{rule_id}}' },
        ...RULE_FIELDS.map((f) =>
          f.name === 'criteria'
            ? { ...f, example: [{ field: 'amount', operator: 'equals', allowable_drift: 0 }, { field: 'reference', operator: 'equals' }] }
            : f.name === 'description'
              ? { ...f, example: 'exact amount, exact reference' }
              : f,
        ),
      ],
    },
    {
      id: 'delete-rule',
      title: 'Delete a matching rule',
      method: 'DELETE',
      path: '/reconciliation/matching-rules/{id}',
      summary: 'Removes a rule. Answers {"message": "Matching rule deleted successfully"}.',
      successStatus: 200,
      destructive: true,
      tips: ['Deleting it again is 404 RECON_RULE_NOT_FOUND. Finished runs keep their snapshot.'],
      fields: [
        { name: 'id', label: 'Matching rule', in: 'path', kind: 'ref', ref: 'rule', required: true, help: 'Which rule to delete. Only delete rules you created.', example: '{{rule_id}}' },
      ],
    },
    {
      id: 'upload-file',
      title: 'Upload a statement (file)',
      method: 'POST',
      path: '/reconciliation/upload',
      summary: 'Uploads a CSV statement as multipart form data and returns an upload_id and how many lines were read.',
      details:
        'The CSV needs a header row with `id,amount,currency,reference,description,date`. Amounts are in major units (25.00), and dates are RFC 3339 or YYYY-MM-DD. Download `/samples/recon-statement.csv` and pick it below.',
      bodyMode: 'multipart',
      successStatus: 200,
      tips: [
        'No file and no url is 400 RECON_UPLOAD_FAILED.',
        'A file bigger than the server upload limit is 413 GEN_PAYLOAD_TOO_LARGE.',
      ],
      fields: [
        { name: 'file', label: 'Statement file', in: 'form', kind: 'file', required: true, help: 'A CSV statement with columns id, amount, currency, reference, description, date. The bundled sample is pre-selected; pick your own file to replace it.', example: '/samples/recon-statement.csv', default: '/samples/recon-statement.csv' },
        { name: 'source', label: 'Source', in: 'form', kind: 'text', help: 'Where the statement came from, e.g. "bank-statement" or "stripe". Stored on every external line.', example: 'bank-statement' },
      ],
    },
    {
      id: 'upload-url-form',
      title: 'Upload a statement (URL, form)',
      method: 'POST',
      path: '/reconciliation/upload',
      summary: 'Asks Jblink to download the statement from a URL, sent as an HTML-style form (application/x-www-form-urlencoded).',
      details:
        'For safety Jblink only fetches from hosts in `JBLINK_UPLOAD_DOMAIN_WHITELIST` (comma-separated). It is **empty by default**, so every URL is refused with 400 `RECON_UPLOAD_HOST_NOT_ALLOWED` until you set it. Hosts that resolve to private or loopback addresses (localhost, 127.0.0.1, 10.x) are always refused.',
      bodyMode: 'urlencoded',
      successStatus: 200,
      exampleOutcome: { status: 400, code: 'RECON_UPLOAD_HOST_NOT_ALLOWED', why: "the example URL's host (example.com) is not in JBLINK_UPLOAD_DOMAIN_WHITELIST, which is empty by default, so Jblink refuses to download from it." },
      tips: ['A malformed URL is 400 RECON_UPLOAD_URL_INVALID. A missing url is 400 RECON_UPLOAD_FAILED.'],
      fields: [
        { name: 'url', label: 'Statement URL', in: 'form', kind: 'text', required: true, help: 'A public http(s) URL to a CSV statement on a whitelisted host.', example: 'https://example.com/statement.csv' },
        { name: 'source', label: 'Source', in: 'form', kind: 'text', help: 'Where the statement came from.', example: 'bank' },
      ],
    },
    {
      id: 'upload-url-json',
      title: 'Upload a statement (URL, JSON)',
      method: 'POST',
      path: '/reconciliation/upload',
      summary: 'Same as the form variant, but the url and source are sent as a JSON body.',
      details: 'The same host whitelist applies: with the default empty `JBLINK_UPLOAD_DOMAIN_WHITELIST` this answers 400 `RECON_UPLOAD_HOST_NOT_ALLOWED`.',
      successStatus: 200,
      exampleOutcome: { status: 400, code: 'RECON_UPLOAD_HOST_NOT_ALLOWED', why: "the example URL's host (example.com) is not in JBLINK_UPLOAD_DOMAIN_WHITELIST, which is empty by default, so Jblink refuses to download from it." },
      tips: ['{"source": "bank"} with no url is 400 RECON_UPLOAD_FAILED.'],
      fields: [
        { name: 'url', label: 'Statement URL', in: 'body', kind: 'text', required: true, help: 'A public http(s) URL to a CSV statement on a whitelisted host.', example: 'https://example.com/statement.csv' },
        { name: 'source', label: 'Source', in: 'body', kind: 'text', help: 'Where the statement came from.', example: 'bank' },
      ],
    },
    {
      id: 'start',
      title: 'Start reconciliation',
      method: 'POST',
      path: '/reconciliation/start',
      summary: 'Starts matching an uploaded statement against the ledger and returns a reconciliation_id at once.',
      details: 'The run happens in the background. Call **Get a reconciliation** to see `status` (pending → in_progress → completed) and the matched and unmatched counts.',
      successStatus: 200,
      tips: [
        'A missing upload_id or strategy is 400 GEN_MALFORMED_REQUEST.',
        'one_to_many or many_to_one without grouping_criteria is 400 GEN_VALIDATION_ERROR.',
      ],
      fields: [
        { name: 'upload_id', label: 'Upload', in: 'body', kind: 'ref', ref: 'upload', required: true, help: 'The upload_… id from an upload call above.', example: '{{upload_id}}' },
        ...RUN_OPTIONS(true),
      ],
    },
    {
      id: 'start-instant',
      title: 'Start instant reconciliation',
      method: 'POST',
      path: '/reconciliation/start-instant',
      summary: 'Matches external transactions sent inline (no upload step) and returns a reconciliation_id.',
      details: 'Good for a few lines or for automated checks. You can send up to 10,000 external transactions. Amounts are decimal major units (1000.0 = one thousand dollars).',
      successStatus: 200,
      tips: ['An empty or missing external_transactions is 400 RECON_EXTERNAL_TXNS_REQUIRED.'],
      fields: [
        {
          name: 'external_transactions',
          label: 'External transactions',
          in: 'body',
          kind: 'json',
          required: true,
          help: 'A list of {id, amount, currency, reference, description, date, source}, one per bank line. amount is in major units, and date is RFC 3339.',
          example: [
            {
              id: 'ext-fund-{{run}}',
              amount: 1000.0,
              currency: 'USD',
              reference: 'seed-fund-{{run}}',
              description: 'Initial funding',
              date: '{{now}}',
              source: 'bank',
            },
          ],
        },
        ...RUN_OPTIONS(false),
      ],
    },
    {
      id: 'get',
      title: 'Get a reconciliation',
      method: 'GET',
      path: '/reconciliation/{id}',
      summary: 'Shows a run\'s status, matched and unmatched counts, whether it was a dry run, and start/finish times.',
      successStatus: 200,
      tips: ['An unknown id is 404 RECON_NOT_FOUND.'],
      fields: [
        { name: 'id', label: 'Reconciliation', in: 'path', kind: 'ref', ref: 'reconciliation', required: true, help: 'The recon_… id returned by a start call.', example: '{{recon_id}}' },
      ],
    },
  ],
};
