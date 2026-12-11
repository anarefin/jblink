import type { FeatureSpec } from './types';
import { ledgers } from './ledgers';
import { system } from './system';
import { identities } from './identities';
import { balances } from './balances';
import { transactions } from './transactions';
import { holds } from './holds';
import { bulkRefunds } from './bulk-refunds';
import { monitors } from './monitors';
import { accounts } from './accounts';
import { metadata } from './metadata';
import { apiKeys } from './api-keys';
import { hooks } from './hooks';
import { reconciliation } from './reconciliation';
import { search } from './search';
import { admin } from './admin';

/** Every feature page, in sidebar order within its group. */
export const FEATURES: FeatureSpec[] = [system, ledgers, identities, balances, accounts, transactions, holds, bulkRefunds, monitors, metadata, hooks, reconciliation, search, apiKeys, admin];

export const GROUP_ORDER: FeatureSpec['group'][] = ['Start here', 'Core ledger', 'Money movement', 'Operations', 'Platform'];

export const featureBySlug = Object.fromEntries(FEATURES.map((f) => [f.slug, f]));

/** Which feature page owns a catalog folder. */
export const featureByFolder: Record<string, FeatureSpec> = Object.fromEntries(
  FEATURES.flatMap((f) => f.folders.map((id) => [id, f])),
);
