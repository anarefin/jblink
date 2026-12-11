'use client';

import { create } from 'zustand';
import { persist, createJSONStorage } from 'zustand/middleware';
import type { ApiResult, Credential, ScenarioRun } from './types';
import { extractEntities, type Entity } from './entities';

export interface Bootstrap {
  backendUp: boolean;
  ready: boolean;
  tenantId?: string;
  tenantName?: string;
  searchEnabled?: boolean;
  error?: string;
  apiUrl: string;
  checkedAt: string;
}

interface ConsoleState {
  /** Default credential for forms and the Request Console. */
  credential: Credential;
  /** Plaintext of an API key you created (used when credential === 'apikey'). */
  apiKey?: string;
  apiKeyLabel?: string;
  /** Postman-compatible collection variables (run, now, ledger_id, bal_alice, ...). */
  vars: Record<string, string>;
  /** Every id seen in a response, by id. Feeds the "pick a seeded thing" dropdowns. */
  entities: Record<string, Entity>;
  scenarioRuns: Record<string, ScenarioRun>;
  seededAt?: string;

  // not persisted
  bootstrap?: Bootstrap;
  activity: ApiResult[];
  lastResult?: ApiResult;
  inspectorOpen: boolean;
  glossaryOpen: boolean;
  paletteOpen: boolean;

  setCredential: (c: Credential) => void;
  setApiKey: (key: string | undefined, label?: string) => void;
  setVar: (k: string, v: string) => void;
  setVars: (v: Record<string, string>) => void;
  record: (r: ApiResult) => void;
  setScenarioRun: (run: ScenarioRun) => void;
  clearScenarioRuns: () => void;
  setBootstrap: (b: Bootstrap) => void;
  markSeeded: () => void;
  setInspectorOpen: (o: boolean) => void;
  setGlossaryOpen: (o: boolean) => void;
  setPaletteOpen: (o: boolean) => void;
  reset: () => void;
}

/** Variables that never change between runs (mirrors the Postman collection). */
export const FIXED_VARS = {
  unknown: '01a22565-59ce-718a-98dc-a5996f66ebba',
};

function freshVars(): Record<string, string> {
  return {
    ...FIXED_VARS,
    run: String(Date.now()),
    now: new Date().toISOString().replace(/\.\d+Z$/, 'Z'),
  };
}

export const useConsole = create<ConsoleState>()(
  persist(
    (set) => ({
      credential: 'master',
      vars: freshVars(),
      entities: {},
      scenarioRuns: {},
      activity: [],
      inspectorOpen: false,
      glossaryOpen: false,
      paletteOpen: false,

      setCredential: (credential) => set({ credential }),
      setApiKey: (apiKey, apiKeyLabel) => set({ apiKey, apiKeyLabel }),
      setVar: (k, v) => set((s) => ({ vars: { ...s.vars, [k]: v } })),
      setVars: (v) => set((s) => ({ vars: { ...s.vars, ...v } })),
      record: (r) =>
        set((s) => {
          const entities = { ...s.entities };
          if (r.ok) for (const e of extractEntities(r.body)) entities[e.id] = { ...entities[e.id], ...e };
          return { lastResult: r, activity: [r, ...s.activity].slice(0, 100), entities };
        }),
      setScenarioRun: (run) => set((s) => ({ scenarioRuns: { ...s.scenarioRuns, [run.id]: run } })),
      clearScenarioRuns: () => set({ scenarioRuns: {} }),
      setBootstrap: (bootstrap) =>
        set((s) => ({
          bootstrap,
          vars: bootstrap.tenantId ? { ...s.vars, tenant_id: bootstrap.tenantId } : s.vars,
        })),
      markSeeded: () => set({ seededAt: new Date().toISOString() }),
      setInspectorOpen: (inspectorOpen) => set({ inspectorOpen }),
      setGlossaryOpen: (glossaryOpen) => set({ glossaryOpen }),
      setPaletteOpen: (paletteOpen) => set({ paletteOpen }),
      reset: () =>
        set((s) => ({
          vars: { ...freshVars(), ...(s.bootstrap?.tenantId ? { tenant_id: s.bootstrap.tenantId } : {}) },
          entities: {},
          scenarioRuns: {},
          seededAt: undefined,
          apiKey: undefined,
          apiKeyLabel: undefined,
          credential: 'master',
          activity: [],
          lastResult: undefined,
        })),
    }),
    {
      name: 'jblink-console',
      version: 1,
      // Rehydrated explicitly after mount (AppShell) so server and first client render match.
      skipHydration: true,
      storage: createJSONStorage(() => window.localStorage),
      partialize: (s) => ({
        credential: s.credential,
        apiKey: s.apiKey,
        apiKeyLabel: s.apiKeyLabel,
        vars: s.vars,
        entities: s.entities,
        scenarioRuns: s.scenarioRuns,
        seededAt: s.seededAt,
      }),
    },
  ),
);

/** Entities of one kind, newest first. */
export function entitiesOf(entities: Record<string, Entity>, kind: Entity['kind']): Entity[] {
  return Object.values(entities)
    .filter((e) => e.kind === kind)
    .sort((a, b) => b.seenAt.localeCompare(a.seenAt));
}

/** Friendly names for the seed's collection variables. */
export const VAR_LABELS: Record<string, string> = {
  tenant_id: 'Default tenant',
  ledger_id: 'Seed ledger',
  identity_id: 'Jane Doe (individual identity)',
  identity_org_id: 'Acme Corp (organization identity)',
  bal_alice: 'Alice USD balance',
  bal_bob: 'Bob USD balance',
  bal_lineage: 'Lineage-tracked balance',
  bal_cash: '@cash balance (general ledger)',
  txn_fund: 'Funding transaction (@World → Alice)',
  txn_queued: 'Queued transfer (Alice → Bob)',
  hold_1: 'Hold 1 (200.00)',
  hold_2: 'Hold 2 (30.00)',
  hold_3: 'Hold 3 (20.00)',
  batch_id: 'Bulk batch',
  txn_refundable: 'Refundable payment',
  txn_lineage_out: 'Lineage debit',
  monitor_id: 'Balance monitor',
  acct_no: 'Mocked account number',
  account_id: 'Account',
  api_key: 'API key (plaintext)',
  api_key_id: 'API key id',
  hook_id: 'Hook',
  rule_id: 'Matching rule',
  upload_id: 'Recon upload',
  recon_id: 'Reconciliation (upload)',
  recon_instant_id: 'Reconciliation (instant)',
  new_tenant_id: 'Tenant created by scenarios',
  run: 'Run suffix (keeps names unique)',
  now: 'Timestamp captured at run start',
  unknown: 'A UUID that never exists (for 404 cases)',
};
