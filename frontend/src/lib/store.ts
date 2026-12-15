'use client';

import { create } from 'zustand';
import { persist, createJSONStorage } from 'zustand/middleware';
import type { ApiResult, Credential, ScenarioRun } from './types';
import { extractEntities, type Entity } from './entities';

export interface Bootstrap {
  backendUp: boolean;
  ready: boolean;
  /** True when the console's client certificate files are missing (run scripts/dev-certs.sh). */
  certsMissing?: boolean;
  error?: string;
  apiUrl: string;
  checkedAt: string;
}

interface ConsoleState {
  /** Default credential for forms and the Request Console. */
  credential: Credential;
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
      credential: 'console',
      vars: freshVars(),
      entities: {},
      scenarioRuns: {},
      activity: [],
      inspectorOpen: false,
      glossaryOpen: false,
      paletteOpen: false,

      setCredential: (credential) => set({ credential }),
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
      setBootstrap: (bootstrap) => set({ bootstrap }),
      markSeeded: () => set({ seededAt: new Date().toISOString() }),
      setInspectorOpen: (inspectorOpen) => set({ inspectorOpen }),
      setGlossaryOpen: (glossaryOpen) => set({ glossaryOpen }),
      setPaletteOpen: (paletteOpen) => set({ paletteOpen }),
      reset: () =>
        set(() => ({
          vars: freshVars(),
          entities: {},
          scenarioRuns: {},
          seededAt: undefined,
          credential: 'console',
          activity: [],
          lastResult: undefined,
        })),
    }),
    {
      name: 'jblink-console',
      version: 2,
      // v1 data (credential profiles, ids, variables) belongs to the retired key-based access model
      // and an older database; start clean with the console identity.
      migrate: () => ({ credential: 'console', vars: freshVars(), entities: {}, scenarioRuns: {} }) as unknown as ConsoleState,
      // Rehydrated explicitly after mount (AppShell) so server and first client render match.
      skipHydration: true,
      storage: createJSONStorage(() => window.localStorage),
      partialize: (s) => ({
        credential: s.credential,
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
  ledger_id: 'Seed ledger',
  bal_alice: 'Alice USD balance',
  bal_bob: 'Bob USD balance',
  bal_cash: '@cash balance (general ledger)',
  txn_fund: 'Funding transaction (@World → Alice)',
  txn_queued: 'Queued transfer (Alice → Bob)',
  hold_1: 'Hold 1 (200.00)',
  hold_2: 'Hold 2 (30.00)',
  hold_3: 'Hold 3 (20.00)',
  batch_id: 'Bulk batch',
  txn_refundable: 'Refundable payment',
  txn_reversible: 'Reversible payment',
  monitor_id: 'Balance monitor',
  rule_id: 'Matching rule',
  upload_id: 'Recon upload',
  recon_id: 'Reconciliation (upload)',
  recon_instant_id: 'Reconciliation (instant)',
  run: 'Run suffix (keeps names unique)',
  now: 'Timestamp captured at run start',
  unknown: 'A UUID that never exists (for 404 cases)',
};
