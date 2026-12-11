import type { ApiRequest } from '@/lib/types';

/**
 * A guided, step-by-step walkthrough that sends REAL requests and explains each result.
 * Steps run in order; values captured from one step are available to later steps as
 * {{tut_<name>}} variables (stored in the console's variable store).
 */
export interface TutorialStep {
  title: string;
  /** Shown before running: what we are about to do and why (plain English, `code` and **bold** allowed). */
  explain: string;
  request: ApiRequest; // strings may use {{run}}, {{now}}, {{tut_*}} and seed vars
  /** HTTP statuses that count as "this step did what we wanted". */
  expectStatus: number[];
  /** Save response fields as variables: { tut_ledger: 'ledger_id' } (dot paths allowed). */
  capture?: Record<string, string>;
  /** Shown after running: explain what the response means. May read the parsed body and headers. */
  takeaway: (body: any, status: number, headers: Record<string, string>) => string; // eslint-disable-line @typescript-eslint/no-explicit-any
  /** Side effect after an expected result (e.g. store an API key in the console). */
  onResult?: (body: any, status: number) => void; // eslint-disable-line @typescript-eslint/no-explicit-any
  /** Shown (amber) when the status was not one we expected. */
  hint?: string;
  /** Glossary ids relevant to this step. */
  concepts?: string[];
}

export interface Tutorial {
  slug: string;
  title: string;
  summary: string;
  minutes: number;
  level: 'Beginner' | 'Intermediate';
  /** Glossary ids worth reading first. */
  concepts: string[];
  /** Feature pages to explore after finishing. */
  related: { href: string; label: string }[];
  steps: TutorialStep[];
}
