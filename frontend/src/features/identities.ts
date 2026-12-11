import type { FeatureSpec, FieldSpec } from './types';

/**
 * Identities: the people and businesses behind balances.
 * Source of truth: ledger-web/.../controller/IdentityController.java, dto/request/IdentityRequest.java,
 * IdentityFieldsRequest.java, FilterRequest.java; filterable fields from FilterSchemas.IDENTITIES;
 * tokenizable fields from service/domain/TokenizableField.java.
 */

const TOKENIZABLE_FIELDS = [
  { value: 'first_name', label: 'first_name' },
  { value: 'last_name', label: 'last_name' },
  { value: 'other_names', label: 'other_names' },
  { value: 'email_address', label: 'email_address' },
  { value: 'phone_number', label: 'phone_number' },
  { value: 'street', label: 'street' },
  { value: 'post_code', label: 'post_code' },
];

const identityField: FieldSpec = {
  name: 'id',
  label: 'Identity',
  in: 'path',
  kind: 'ref',
  ref: 'identity',
  required: true,
  help: 'The identity id (starts with idt_). Pick one you created or seeded.',
  example: '{{identity_id}}',
};

const modeField: FieldSpec = {
  name: 'mode',
  label: 'Token format',
  in: 'query',
  kind: 'select',
  help: 'How the token looks. format_preserving (the default) keeps the shape of the value, so an email still looks like an email; standard stores an opaque encrypted string.',
  options: [
    { value: 'format_preserving', label: 'format_preserving — token keeps the value’s shape (default)' },
    { value: 'standard', label: 'standard — opaque encrypted token' },
  ],
  advanced: true,
};

/** The person / business fields shared by create and update. Every field is optional. */
const profileFields: FieldSpec[] = [
  {
    name: 'identity_type',
    label: 'Type',
    in: 'body',
    kind: 'select',
    help: 'What kind of owner this is. Use individual for a person and organization for a company. Jblink stores it as a label; it does not change any rules.',
    options: [
      { value: 'individual', label: 'individual — a person' },
      { value: 'organization', label: 'organization — a business' },
    ],
    example: 'individual',
  },
  { name: 'first_name', label: 'First name', in: 'body', kind: 'text', help: 'Given name of a person. Leave empty for an organization.', example: 'Jane' },
  { name: 'last_name', label: 'Last name', in: 'body', kind: 'text', help: 'Family name of a person. Leave empty for an organization.', example: 'Doe {{run}}' },
  {
    name: 'organization_name',
    label: 'Organization name',
    in: 'body',
    kind: 'text',
    help: 'Legal or trading name of a business. Use this instead of first/last name when the type is organization.',
    placeholder: 'Acme Corp',
  },
  { name: 'email_address', label: 'Email', in: 'body', kind: 'text', help: 'Contact email. Stored as plain text unless you tokenize it later.', example: 'jane.doe@example.com' },
  { name: 'phone_number', label: 'Phone', in: 'body', kind: 'text', help: 'Contact phone number, ideally in international format (+1…).', example: '+15550100' },
  {
    name: 'dob',
    label: 'Date of birth',
    in: 'body',
    kind: 'text',
    help: 'A date like 1990-05-01 (or a full RFC 3339 timestamp). Comes back as a timestamp at midnight UTC.',
    example: '1990-05-01',
    placeholder: 'YYYY-MM-DD',
  },
  {
    name: 'meta_data',
    label: 'Metadata',
    in: 'body',
    kind: 'json',
    help: 'Any extra JSON you want to keep with the identity, such as a customer tier or your own user id. Not interpreted by Jblink.',
    example: { customer_tier: 'gold' },
  },
  { name: 'gender', label: 'Gender', in: 'body', kind: 'text', help: 'Free text; Jblink does not validate it.', example: 'female', advanced: true },
  { name: 'other_names', label: 'Other names', in: 'body', kind: 'text', help: 'Middle names or aliases.', advanced: true },
  { name: 'nationality', label: 'Nationality', in: 'body', kind: 'text', help: 'Usually a two-letter country code such as US.', example: 'US', advanced: true },
  {
    name: 'category',
    label: 'Category',
    in: 'body',
    kind: 'text',
    help: 'Your own grouping label, e.g. merchant, customer or vendor. Handy for filtering later.',
    advanced: true,
  },
  { name: 'street', label: 'Street', in: 'body', kind: 'text', help: 'Street address line.', advanced: true },
  { name: 'city', label: 'City', in: 'body', kind: 'text', help: 'City of the address.', example: 'Austin', advanced: true },
  { name: 'state', label: 'State', in: 'body', kind: 'text', help: 'State, province or region.', advanced: true },
  { name: 'post_code', label: 'Post code', in: 'body', kind: 'text', help: 'Postal or ZIP code.', advanced: true },
  { name: 'country', label: 'Country', in: 'body', kind: 'text', help: 'Country of the address, e.g. US.', example: 'US', advanced: true },
];

export const identities: FeatureSpec = {
  slug: 'identities',
  title: 'Identities',
  group: 'Core ledger',
  icon: 'Users',
  tagline: 'People and businesses that own balances.',
  intro: `An **identity** is a record of *who* owns money: a person (Jane Doe) or a business (Acme Corp). It holds contact and address details such as name, email, phone and date of birth. An identity holds no money itself.

You link an identity to a balance, either when you create the balance (\`identity_id\`) or later with **Balances → Link balance to identity**. Accounts need an identity too, and fund-lineage balances cannot be created without one.

Identities often hold personal data (PII). Jblink can **tokenize** a field: it replaces the stored value with an encrypted token, and only **detokenize** returns the real value. Tokenizing needs an encryption key on the server, so it is off in the default local setup.`,
  diagram: `Identity "Jane Doe"   (idt_…)
 ├─ Balance  USD wallet   (bln_…, identity_id = idt_…)
 └─ Account  Jblink Bank 1234567890  (acc_…)`,
  concepts: ['identity', 'balance', 'account', 'tokenization', 'meta-data', 'filter', 'pagination'],
  folders: ['03'],
  related: ['balances', 'accounts', 'metadata'],
  requires: {
    kind: 'tokenization',
    message:
      'Tokenize calls answer 403 IDT_TOKENIZATION_DISABLED under the default docker compose, because no tokenization key is configured. Set JBLINK_TOKENIZATION_SECRET (32 bytes, or base64 of 32 bytes) on the backend to try them. Everything else on this page works without it.',
  },
  endpoints: [
    {
      id: 'create',
      title: 'Create an identity',
      method: 'POST',
      path: '/identities',
      summary: 'Creates a person or business record and returns it with its new id (idt_…).',
      details:
        'Every field is optional, so a business can skip first and last name. Fields you leave out come back as empty strings.',
      successStatus: 201,
      tips: [
        'Nothing is unique here: sending the same body twice creates two identities.',
        'For a business, set Type to organization and fill Organization name instead of first/last name.',
      ],
      fields: profileFields,
    },
    {
      id: 'get',
      title: 'Get an identity',
      method: 'GET',
      path: '/identities/{id}',
      summary: 'Fetches one identity by its id.',
      details: 'Tokenized fields come back as their token, not the real value. Use **Detokenize** to read them.',
      successStatus: 200,
      tips: ['An unknown id answers 404 IDT_NOT_FOUND.'],
      fields: [identityField],
    },
    {
      id: 'update',
      title: 'Update an identity',
      method: 'PUT',
      path: '/identities/{id}',
      summary: 'Changes only the fields you send; every other field keeps its current value.',
      details:
        'Despite being a PUT, this works like a patch. Empty fields are ignored, so you cannot blank a field with this call. `meta_data` is merged into the existing metadata, not replaced.',
      successStatus: 200,
      tips: [
        'A body with no non-empty field is rejected with 400 GEN_BAD_REQUEST "No fields provided for update".',
        'If a field is tokenized, the new value is tokenized too. It never goes back to plain text.',
      ],
      fields: [
        identityField,
        ...profileFields.map((f) => ({ ...f, example: f.name === 'phone_number' ? '+15550199' : undefined })),
      ],
    },
    {
      id: 'delete',
      title: 'Delete an identity',
      method: 'DELETE',
      path: '/identities/{id}',
      summary: 'Permanently removes an identity that nothing points to.',
      successStatus: 200,
      destructive: true,
      tips: [
        'An identity still linked to a balance or account is refused with 409 GEN_CONFLICT. Create a throwaway identity to try this.',
      ],
      fields: [{ ...identityField, example: undefined, help: 'The identity to delete. Pick one you created yourself, not a seeded one.' }],
    },
    {
      id: 'list',
      title: 'List identities',
      method: 'GET',
      path: '/identities',
      summary: 'Lists identities, newest first, 20 per page unless you set a limit.',
      details:
        'You can also filter with query parameters named `<field>_<operator>`, e.g. `identity_type_eq=organization`. For richer filters use **Filter identities**.',
      successStatus: 200,
      fields: [
        { name: 'limit', label: 'Limit', in: 'query', kind: 'number', help: 'How many rows to return (1–100).', default: 20, example: 10 },
        { name: 'offset', label: 'Offset', in: 'query', kind: 'number', help: 'How many rows to skip, for paging.', example: 0, advanced: true },
        {
          name: 'identity_type_eq',
          label: 'Type is',
          in: 'query',
          kind: 'select',
          help: 'Only show people or only businesses.',
          options: [
            { value: 'individual', label: 'individual' },
            { value: 'organization', label: 'organization' },
          ],
          advanced: true,
        },
        { name: 'last_name_ilike', label: 'Last name contains', in: 'query', kind: 'text', help: 'Case-insensitive match; use % as a wildcard.', example: '%doe%', advanced: true },
      ],
    },
    {
      id: 'filter',
      title: 'Filter identities',
      method: 'POST',
      path: '/identities/filter',
      summary: 'Searches identities with a list of filters, sorting and an optional total count.',
      details:
        'Same body shape as every other `/filter` endpoint. With **Include total count** on, the answer is `{data, total_count}` instead of a bare list.',
      successStatus: 200,
      tips: [
        'A tokenized field is compared against its stored token, so filtering by the real email of a tokenized identity finds nothing.',
        'An unknown field is rejected with 400 GEN_VALIDATION_ERROR. Try it with "Send anyway".',
      ],
      fields: [
        {
          name: 'filters',
          label: 'Filters',
          in: 'body',
          kind: 'filters',
          filterFields: [
            'identity_id',
            'identity_type',
            'first_name',
            'last_name',
            'other_names',
            'organization_name',
            'category',
            'email_address',
            'phone_number',
            'gender',
            'dob',
            'nationality',
            'street',
            'city',
            'state',
            'post_code',
            'country',
            'created_at',
            'meta_data.customer_tier',
          ],
          help: 'Every row is one condition: field, operator, value.',
          example: [{ field: 'first_name', operator: 'eq', value: 'Jane' }],
        },
        {
          name: 'logical_operator',
          label: 'Combine with',
          in: 'body',
          kind: 'select',
          help: 'and = all filters must match; or = any filter may match.',
          options: [
            { value: 'and', label: 'and — all must match' },
            { value: 'or', label: 'or — any may match' },
          ],
          advanced: true,
        },
        { name: 'limit', label: 'Limit', in: 'body', kind: 'number', help: 'Max rows (1–100).', example: 5 },
        { name: 'offset', label: 'Offset', in: 'body', kind: 'number', help: 'How many matching rows to skip, for paging.', advanced: true },
        { name: 'sort_by', label: 'Sort by', in: 'body', kind: 'text', help: 'Field to sort on, e.g. created_at or last_name.', example: 'created_at', advanced: true },
        {
          name: 'sort_order',
          label: 'Sort order',
          in: 'body',
          kind: 'select',
          help: 'asc = oldest (or A) first, desc = newest (or Z) first.',
          options: [
            { value: 'asc', label: 'asc' },
            { value: 'desc', label: 'desc' },
          ],
          advanced: true,
        },
        { name: 'include_count', label: 'Include total count', in: 'body', kind: 'boolean', help: 'Also return how many rows match in total (slower on big tables).', example: true },
      ],
    },
    {
      id: 'tokenized-fields',
      title: 'See which fields are tokenized',
      method: 'GET',
      path: '/identities/{id}/tokenized-fields',
      summary: 'Lists the names of the fields on this identity that are currently stored as tokens.',
      details: 'Returns `{"tokenized_fields": [...]}`. An empty list means every field is stored as plain text.',
      successStatus: 200,
      fields: [identityField],
    },
    {
      id: 'tokenize-field',
      title: 'Tokenize one field',
      method: 'POST',
      path: '/identities/{id}/tokenize/{field}',
      summary: 'Replaces one stored field with an encrypted token, so the real value no longer appears in reads, lists or search.',
      details:
        'Only these fields can be tokenized: first_name, last_name, other_names, email_address, phone_number, street, post_code. Use **Detokenize** to get the real value back.',
      successStatus: 200,
      tips: [
        'Answers 403 IDT_TOKENIZATION_DISABLED under the default docker compose, because no tokenization key is configured.',
        'Any other field name is refused with 400 IDT_FIELD_NOT_TOKENIZABLE.',
      ],
      fields: [
        identityField,
        {
          name: 'field',
          label: 'Field',
          in: 'path',
          kind: 'select',
          required: true,
          help: 'Which field to tokenize.',
          options: TOKENIZABLE_FIELDS,
          example: 'email_address',
        },
        { ...modeField, example: 'format_preserving' },
      ],
    },
    {
      id: 'tokenize',
      title: 'Tokenize several fields',
      method: 'POST',
      path: '/identities/{id}/tokenize',
      summary: 'Tokenizes every field in the list in one call.',
      details: 'Same rules as **Tokenize one field**, for a list of fields.',
      successStatus: 200,
      tips: [
        'Answers 403 IDT_TOKENIZATION_DISABLED under the default docker compose, because no tokenization key is configured.',
        'An empty list is rejected with 400 GEN_VALIDATION_ERROR "at least one field must be specified".',
      ],
      fields: [
        identityField,
        {
          name: 'fields',
          label: 'Fields',
          in: 'body',
          kind: 'tags',
          required: true,
          help: 'Comma-separated field names, e.g. first_name, email_address. Allowed: first_name, last_name, other_names, email_address, phone_number, street, post_code.',
          example: ['first_name'],
        },
        { ...modeField, example: 'standard' },
      ],
    },
    {
      id: 'detokenize-field',
      title: 'Detokenize one field',
      method: 'GET',
      path: '/identities/{id}/detokenize/{field}',
      summary: 'Returns the real value of one tokenized field. The stored token stays as it is.',
      details: 'Returns `{"field": "...", "value": "..."}`. Every detokenize call is written to the audit log with the caller’s key id.',
      successStatus: 200,
      tips: ['A field that is not tokenized answers 400 IDT_FIELD_NOT_TOKENIZED, so tokenize it first.'],
      fields: [
        identityField,
        {
          name: 'field',
          label: 'Field',
          in: 'path',
          kind: 'select',
          required: true,
          help: 'Which tokenized field to read.',
          options: TOKENIZABLE_FIELDS,
          example: 'email_address',
        },
      ],
    },
    {
      id: 'detokenize',
      title: 'Detokenize several fields',
      method: 'POST',
      path: '/identities/{id}/detokenize',
      summary: 'Returns the real values of the listed tokenized fields, or of all of them if the list is empty.',
      details: 'Returns `{"fields": {"email_address": "...", ...}}`. With nothing tokenized, the answer is `{"fields": {}}`.',
      successStatus: 200,
      fields: [
        identityField,
        {
          name: 'fields',
          label: 'Fields',
          in: 'body',
          kind: 'tags',
          help: 'Comma-separated field names to read. Leave empty to read every tokenized field.',
          example: [],
        },
      ],
    },
  ],
  browse: {
    path: '/identities?limit=50',
    columns: [
      { key: 'identity_id', label: 'Id' },
      { key: 'identity_type', label: 'Type' },
      { key: 'first_name', label: 'First name' },
      { key: 'last_name', label: 'Last name' },
      { key: 'organization_name', label: 'Organization' },
      { key: 'email_address', label: 'Email' },
      { key: 'created_at', label: 'Created' },
    ],
    emptyText: 'No identities yet. Click "Seed demo data" in the top bar, or create one in the Try it tab.',
  },
};
