import type { Tutorial } from './types';
import { money101 } from './money-101';
import { holds } from './holds';
import { refundsIdempotency } from './refunds-idempotency';
import { reconciliation } from './reconciliation';

/** All tutorials, in the order shown on /learn. Each lives in its own file in this folder. */
export const TUTORIALS: Tutorial[] = [money101, holds, refundsIdempotency, reconciliation];

export const tutorialBySlug: Record<string, Tutorial> = Object.fromEntries(TUTORIALS.map((t) => [t.slug, t]));
