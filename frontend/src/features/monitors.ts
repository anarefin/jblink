import type { FeatureSpec, FieldOption } from './types';

/**
 * Source of truth for fields: src/main/java/com/jblink/ledger/web/dto/request/CreateBalanceMonitorRequest.java,
 * validation/CreateBalanceMonitorValidator.java, mapper/BalanceMonitorMapper.java (PUT patch),
 * service/domain/MonitorConditions.java and BalanceMonitorController.java.
 */

const FIELD_OPTIONS: FieldOption[] = [
  { value: 'balance', label: 'balance — money in the balance (credits − debits)' },
  { value: 'credit_balance', label: 'credit_balance — total ever received' },
  { value: 'debit_balance', label: 'debit_balance — total ever sent' },
  { value: 'inflight_balance', label: 'inflight_balance — net amount on hold' },
  { value: 'inflight_credit_balance', label: 'inflight_credit_balance — held, incoming' },
  { value: 'inflight_debit_balance', label: 'inflight_debit_balance — held, outgoing' },
];

const OPERATOR_OPTIONS: FieldOption[] = [
  { value: '>', label: '>  greater than' },
  { value: '>=', label: '>= greater than or equal' },
  { value: '<', label: '<  less than' },
  { value: '<=', label: '<= less than or equal' },
  { value: '=', label: '=  equal to' },
  { value: '!=', label: '!= not equal to' },
];

const TRIGGER_OPTIONS: FieldOption[] = [
  { value: 'edge', label: 'edge — fire once each time the condition becomes true', help: 'edge (default): fires when the condition flips from false to true, then stays quiet until it has been false again.' },
  { value: 'level', label: 'level — fire on every change while it is true', help: 'level: fires on every balance update for as long as the condition holds. Noisier, but you never miss a state.' },
];

export const monitors: FeatureSpec = {
  slug: 'monitors',
  title: 'Balance monitors',
  group: 'Operations',
  icon: 'BellRing',
  tagline: 'Get notified when a balance crosses a threshold.',
  intro: `A **balance monitor** watches one balance and fires a notification when a **condition** about it is true. For example: "Alice's balance is greater than 5000.00", or "the fees balance has dropped below 0".

A condition has four parts: a \`field\` (which number to look at, usually \`balance\`), an \`operator\` (\`>\`, \`<\`, \`>=\`, \`<=\`, \`=\` or \`!=\`), a \`value\` in normal units, and a \`precision\`. Jblink compares in minor units, so \`value: 5000\` with \`precision: 100\` is stored as \`precise_value: 500000\` and compared with the balance's stored integer. Use the balance's own precision.

The **trigger** decides how often it fires. \`edge\` (the default) fires once when the condition becomes true and stays quiet until it has been false again. \`level\` fires on every balance change for as long as the condition holds. A monitor is checked after each transaction that touches the balance. When an \`edge\` monitor fires, it records that in \`condition_state\` (read it with GET). Jblink no longer sends webhooks, so nothing is pushed to a URL.`,
  diagram: `  monitor: Alice.balance  >  5000.00   (precise_value 500000)

  Alice balance:  4000 ──▶ 5200 ──▶ 5600 ──▶ 4800 ──▶ 5100
  condition:      false    TRUE     TRUE     false    TRUE
  edge fires:              ●                          ●
  level fires:             ●        ●                 ●`,
  concepts: ['balance-monitor', 'balance', 'precision', 'minor-units', 'inflight'],
  folders: ['11'],
  related: ['balances', 'transactions'],
  endpoints: [
    {
      id: 'create',
      title: 'Create a monitor',
      method: 'POST',
      path: '/balance-monitors',
      summary: 'Starts watching a balance for a condition and returns the monitor (mon_…).',
      details:
        'The answer echoes the condition with its computed `precise_value` and, for edge monitors, the current `condition_state` (whether the condition is true right now). Then move money with **Transactions** to push the balance across the threshold.',
      successStatus: 201,
      tips: [
        'balance_id, condition.field, condition.operator and condition.precision are required; an unknown field or operator is 400 GEN_VALIDATION_ERROR.',
        'value may be 0 (e.g. "balance < 0" catches overdrafts).',
        'call_back_url is stored but never shown again in responses, and PUT cannot change it.',
      ],
      fields: [
        {
          name: 'balance_id',
          label: 'Balance',
          in: 'body',
          kind: 'ref',
          ref: 'balance',
          required: true,
          help: 'The balance to watch (bln_…).',
          example: '{{bal_alice}}',
        },
        {
          name: 'condition.field',
          label: 'Watch field',
          in: 'body',
          kind: 'select',
          required: true,
          help: 'Which number of the balance to compare.',
          options: FIELD_OPTIONS,
          default: 'balance',
          example: 'balance',
        },
        {
          name: 'condition.operator',
          label: 'Operator',
          in: 'body',
          kind: 'select',
          required: true,
          help: 'How to compare the field with the value.',
          options: OPERATOR_OPTIONS,
          example: '>',
        },
        {
          name: 'condition.value',
          label: 'Threshold value',
          in: 'body',
          kind: 'number',
          help: 'The threshold in normal units, e.g. 5000 for 5,000.00. Empty means 0.',
          example: 5000,
        },
        {
          name: 'condition.precision',
          label: 'Precision',
          in: 'body',
          kind: 'number',
          required: true,
          help: 'A positive whole number, normally the balance’s precision (100 for cents). value × precision is what gets compared.',
          default: 100,
          example: 100,
        },
        {
          name: 'trigger',
          label: 'Trigger',
          in: 'body',
          kind: 'select',
          help: 'edge (default) or level. Anything else is 400.',
          options: TRIGGER_OPTIONS,
          example: 'edge',
        },
        {
          name: 'description',
          label: 'Description',
          in: 'body',
          kind: 'text',
          help: 'A label for people, e.g. "Alice above 5000".',
          example: 'Alice above 5000 {{run}}',
        },
        {
          name: 'call_back_url',
          label: 'Callback URL',
          in: 'body',
          kind: 'text',
          help: 'A URL stored with the monitor for your own systems. Jblink never calls it and never shows it again.',
          example: 'https://example.com/monitor',
          advanced: true,
        },
      ],
    },
    {
      id: 'get',
      title: 'Get a monitor',
      method: 'GET',
      path: '/balance-monitors/{id}',
      summary: 'Fetches one monitor by its id, with its condition and trigger.',
      successStatus: 200,
      tips: ['An unknown id is 404 BAL_MONITOR_NOT_FOUND.'],
      fields: [
        {
          name: 'id',
          label: 'Monitor',
          in: 'path',
          kind: 'ref',
          ref: 'monitor',
          required: true,
          help: 'The monitor id (starts with mon_).',
          example: '{{monitor_id}}',
        },
      ],
    },
    {
      id: 'list',
      title: 'List monitors',
      method: 'GET',
      path: '/balance-monitors',
      summary: 'Lists every monitor.',
      successStatus: 200,
      fields: [],
    },
    {
      id: 'list-by-balance',
      title: 'Monitors for a balance',
      method: 'GET',
      path: '/balance-monitors/balances/{balance_id}',
      summary: 'Lists the monitors watching one balance.',
      details: 'A balance with no monitors — or one that does not exist — gives an empty list, not a 404.',
      successStatus: 200,
      fields: [
        {
          name: 'balance_id',
          label: 'Balance',
          in: 'path',
          kind: 'ref',
          ref: 'balance',
          required: true,
          help: 'The balance whose monitors you want.',
          example: '{{bal_alice}}',
        },
      ],
    },
    {
      id: 'update',
      title: 'Update a monitor',
      method: 'PUT',
      path: '/balance-monitors/{id}',
      summary: 'Changes only the parts you send: description, trigger, or pieces of the condition.',
      details:
        'A partial update: leave a field empty to keep it. The answer is just `{ message }`; use **Get a monitor** to see the result.\n\nPrecision is only changed together with a value. If you send `condition.precision` without `condition.value`, the precision is left as it was, and the answer adds `precision_unchanged: true` to warn you.',
      successStatus: 200,
      tips: ['An unknown id is 404 BAL_MONITOR_NOT_FOUND.'],
      fields: [
        {
          name: 'id',
          label: 'Monitor',
          in: 'path',
          kind: 'ref',
          ref: 'monitor',
          required: true,
          help: 'Which monitor to change.',
          example: '{{monitor_id}}',
        },
        {
          name: 'description',
          label: 'Description',
          in: 'body',
          kind: 'text',
          help: 'New label.',
          example: 'Alice above 2500',
        },
        {
          name: 'condition.value',
          label: 'Threshold value',
          in: 'body',
          kind: 'number',
          help: 'New threshold in normal units.',
          example: 2500,
        },
        {
          name: 'condition.precision',
          label: 'Precision',
          in: 'body',
          kind: 'number',
          help: 'Only applied when a value is sent too.',
          example: 100,
        },
        {
          name: 'condition.operator',
          label: 'Operator',
          in: 'body',
          kind: 'select',
          help: 'New comparison.',
          options: OPERATOR_OPTIONS,
          advanced: true,
        },
        {
          name: 'condition.field',
          label: 'Watch field',
          in: 'body',
          kind: 'select',
          help: 'New field to watch.',
          options: FIELD_OPTIONS,
          advanced: true,
        },
        {
          name: 'trigger',
          label: 'Trigger',
          in: 'body',
          kind: 'select',
          help: 'Switch between edge and level.',
          options: TRIGGER_OPTIONS,
          advanced: true,
        },
        {
          name: 'balance_id',
          label: 'Move to balance',
          in: 'body',
          kind: 'ref',
          ref: 'balance',
          help: 'Point the monitor at a different balance.',
          advanced: true,
        },
      ],
    },
    {
      id: 'delete',
      title: 'Delete a monitor',
      method: 'DELETE',
      path: '/balance-monitors/{id}',
      summary: 'Stops watching and removes the monitor for good.',
      successStatus: 200,
      destructive: true,
      fields: [
        {
          name: 'id',
          label: 'Monitor',
          in: 'path',
          kind: 'ref',
          ref: 'monitor',
          required: true,
          help: 'Which monitor to delete. Pick one you created, so the seeded scenarios keep theirs.',
        },
      ],
    },
  ],
  browse: {
    path: '/balance-monitors',
    columns: [
      { key: 'monitor_id', label: 'Id' },
      { key: 'balance_id', label: 'Balance' },
      { key: 'description', label: 'Description' },
      { key: 'condition.field', label: 'Field' },
      { key: 'condition.operator', label: 'Op' },
      { key: 'condition.value', label: 'Value' },
      { key: 'trigger', label: 'Trigger' },
      { key: 'created_at', label: 'Created' },
    ],
    emptyText: 'No monitors yet. Click "Seed demo data" in the top bar, or create one in the Try it tab.',
  },
};
