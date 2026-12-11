/**
 * Jblink IDs carry a type prefix (ldg_, bln_, txn_ …). Any id we see in a response is added to
 * a small registry so forms can offer friendly dropdowns ("alice USD balance") instead of
 * asking a newcomer to paste UUIDs.
 */

export type EntityKind =
  | 'ledger'
  | 'balance'
  | 'identity'
  | 'transaction'
  | 'account'
  | 'monitor'
  | 'rule'
  | 'upload'
  | 'reconciliation'
  | 'hook'
  | 'apikey'
  | 'tenant'
  | 'batch';

export const ENTITY_PREFIX: Record<EntityKind, string> = {
  ledger: 'ldg_',
  balance: 'bln_',
  identity: 'idt_',
  transaction: 'txn_',
  account: 'acc_',
  monitor: 'mon_',
  rule: 'rule_',
  upload: 'upload_',
  reconciliation: 'recon_',
  hook: 'hook_',
  apikey: 'api_key_',
  tenant: 'tnt_',
  batch: 'bulk_',
};

export const ENTITY_LABEL: Record<EntityKind, string> = {
  ledger: 'Ledger',
  balance: 'Balance',
  identity: 'Identity',
  transaction: 'Transaction',
  account: 'Account',
  monitor: 'Balance monitor',
  rule: 'Matching rule',
  upload: 'Recon upload',
  reconciliation: 'Reconciliation',
  hook: 'Hook',
  apikey: 'API key',
  tenant: 'Tenant',
  batch: 'Bulk batch',
};

export interface Entity {
  id: string;
  kind: EntityKind;
  label: string;
  seenAt: string;
}

export function kindOf(id: string): EntityKind | undefined {
  if (id === 'general_ledger_id') return 'ledger';
  // longest prefix first so "api_key_" wins over nothing and "recon_" over "rule_" etc.
  const entries = Object.entries(ENTITY_PREFIX).sort((a, b) => b[1].length - a[1].length);
  return entries.find(([, p]) => id.startsWith(p))?.[0] as EntityKind | undefined;
}

function labelFor(o: Record<string, unknown>, kind: EntityKind, id: string): string {
  const s = (k: string) => (typeof o[k] === 'string' && o[k] ? (o[k] as string) : undefined);
  const person = [s('first_name'), s('last_name')].filter(Boolean).join(' ');
  const meta = (o.meta_data ?? {}) as Record<string, unknown>;
  const owner = typeof meta.owner === 'string' ? meta.owner : undefined;
  switch (kind) {
    case 'balance':
      return [s('indicator') ?? owner, s('currency')].filter(Boolean).join(' ') + ' balance' || id;
    case 'transaction': {
      const amt = o.amount ?? '';
      return `${s('reference') ?? id} · ${amt} ${s('currency') ?? ''} · ${s('status') ?? ''}`.trim();
    }
    case 'identity':
      return person || s('organization_name') || id;
    case 'account':
      return s('name') ?? `${s('bank_name') ?? 'Account'} ${s('number') ?? ''}`.trim();
    default:
      return s('name') ?? s('description') ?? s('reference') ?? id;
  }
}

/** Order matters: an object's *own* id is the most specific id field it carries
 * (a balance also carries ledger_id, a transaction carries balance ids, ...). */
const PRIMARY_ID_FIELDS = [
  'transaction_id',
  'reconciliation_id',
  'upload_id',
  'monitor_id',
  'account_id',
  'rule_id',
  'api_key_id',
  'balance_id',
  'identity_id',
  'batch_id',
  'ledger_id',
  'tenant_id',
];

/** Find the entities a JSON response body describes (object or array of objects). */
export function extractEntities(body: unknown): Entity[] {
  const out: Entity[] = [];
  const now = new Date().toISOString();
  const visit = (o: unknown) => {
    if (!o || typeof o !== 'object' || Array.isArray(o)) return;
    const rec = o as Record<string, unknown>;
    const field = PRIMARY_ID_FIELDS.find((k) => typeof rec[k] === 'string');
    if (field) {
      const id = rec[field] as string;
      const kind = kindOf(id);
      if (kind) out.push({ id, kind, label: labelFor(rec, kind, id), seenAt: now });
    } else if (typeof rec.id === 'string' && typeof rec.url === 'string' && rec.type) {
      out.push({ id: rec.id, kind: 'hook', label: String(rec.name ?? rec.id), seenAt: now });
    }
  };
  if (Array.isArray(body)) body.slice(0, 100).forEach(visit);
  else visit(body);
  return out;
}
