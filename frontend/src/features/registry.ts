import type { FeatureSpec } from './types';
import { ledgers } from './ledgers';
import { system } from './system';
import { identities } from './identities';
import { balances } from './balances';
import { transactions } from './transactions';
import { holds } from './holds';
import { bulkRefunds } from './bulk-refunds';
import { monitors } from './monitors';
import { metadata } from './metadata';
import { apiKeys } from './api-keys';
import { reconciliation } from './reconciliation';
import { admin } from './admin';
import { events } from './events';

/** Every feature page, in sidebar order within its group. */
export const FEATURES: FeatureSpec[] = [system, ledgers, identities, balances, transactions, holds, bulkRefunds, monitors, metadata, events, reconciliation, apiKeys, admin];

export const GROUP_ORDER: FeatureSpec['group'][] = ['Start here', 'Core ledger', 'Money movement', 'Operations', 'Platform'];

export const featureBySlug = Object.fromEntries(FEATURES.map((f) => [f.slug, f]));

/** Which feature page owns a catalog folder. */
export const featureByFolder: Record<string, FeatureSpec> = Object.fromEntries(
  FEATURES.flatMap((f) => f.folders.map((id) => [id, f])),
);
