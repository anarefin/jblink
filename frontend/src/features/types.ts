/**
 * Feature specs drive the feature pages. One file per feature in src/features/*.ts exports a
 * FeatureSpec; the generic <FeaturePage> renders the intro, endpoint forms, scenarios and
 * data browser from it. Write every string for a junior developer who has never seen a
 * ledger: plain English, concrete examples, no jargon without a glossary link.
 */
import type { Credential, HttpMethod } from '@/lib/types';
import type { EntityKind } from '@/lib/entities';

export type FieldKind =
  | 'text'
  | 'textarea'
  | 'number'
  | 'boolean'
  | 'select'
  | 'json' // free JSON value (object/array); textarea with validation
  | 'datetime' // RFC 3339 string, e.g. 2030-01-01T00:00:00Z
  | 'ref' // pick a known entity (seeded or created) — or type an id
  | 'tags' // string[] entered comma-separated
  | 'file' // multipart file part
  | 'filters'; // visual builder for the shared FilterRequest "filters" array (set filterFields)

export type FieldValue = string | number | boolean | string[] | Record<string, unknown> | unknown[];

export interface FieldOption {
  value: string;
  label: string;
  help?: string;
}

export interface FieldSpec {
  /** JSON key (dot path for nesting, e.g. "condition.operator") or path/query param name. */
  name: string;
  label: string;
  in: 'path' | 'query' | 'body' | 'form';
  kind: FieldKind;
  /** One or two plain-English sentences. Shown under the field and in its tooltip. */
  help: string;
  /** Used by the "Fill example" button. Strings may contain {{vars}} (e.g. "{{bal_alice}}"). */
  example?: FieldValue;
  /** Pre-filled value. */
  default?: FieldValue;
  required?: boolean;
  options?: FieldOption[];
  /** For kind "ref": which entity kind the dropdown lists. */
  ref?: EntityKind;
  /** For kind "ref" on balances: also offer indicators like "@World". */
  allowIndicator?: boolean;
  placeholder?: string;
  /** For kind "filters": filterable field names offered in the builder (e.g. ["name", "created_at", "meta_data.env"]). */
  filterFields?: string[];
  /** Hidden under "More options" to keep the form short. */
  advanced?: boolean;
}

export interface EndpointSpec {
  /** Unique within the feature, kebab-case. */
  id: string;
  title: string; // "Create a ledger"
  method: HttpMethod;
  /** Path template with {param} placeholders matching path fields, e.g. "/ledgers/{id}". */
  path: string;
  /** One sentence: what this call does. */
  summary: string;
  /** Optional longer explanation: what changes in the ledger, what comes back. */
  details?: string;
  credential?: Credential; // default 'console'; 'metrics' for GET /metrics
  bodyMode?: 'json' | 'multipart' | 'urlencoded';
  fields: FieldSpec[];
  /** Expected status on success (shown as a hint). */
  successStatus?: number;
  /**
   * Set when "Fill example" is meant to fail, to teach an error: the status and error code the
   * example answers, and why, in one plain sentence. The form labels the example as an expected
   * failure and marks a matching response as expected.
   */
  exampleOutcome?: { status: number; code: string; why: string };
  /** Gotchas / tips, one sentence each. */
  tips?: string[];
  /** Ask for confirmation before sending (delete, suspend, rotate). */
  destructive?: boolean;
}

export interface BrowseSpec {
  path: string; // GET list path, e.g. "/ledgers?limit=50"
  credential?: Credential;
  columns: { key: string; label: string }[];
  emptyText: string;
}

export interface FeatureSpec {
  slug: string; // url: /<slug>
  title: string;
  /** Sidebar group. */
  group: 'Start here' | 'Core ledger' | 'Money movement' | 'Operations' | 'Admin';
  /** lucide-react icon name (see src/components/icons.ts). */
  icon: string;
  tagline: string; // one line under the title
  /** "What is this?" — 2-4 short paragraphs separated by blank lines. `code` in backticks allowed. */
  intro: string;
  /** Optional tiny ASCII flow diagram shown in the intro card. */
  diagram?: string;
  /** Glossary term ids (see src/content/glossary.ts). */
  concepts: string[];
  /** Catalog folder ids ("02") whose scenarios belong to this page. */
  folders: string[];
  endpoints: EndpointSpec[];
  browse?: BrowseSpec;
  /** Optional dependency banner (e.g. a role or an optional service the page needs). */
  requires?: { kind: 'role' | 'service'; message: string };
  related?: string[]; // other feature slugs
  /** Optional hands-on panel shown as the first tab (e.g. the Events page's cursor walkthrough). */
  panel?: 'events-feed';
}
