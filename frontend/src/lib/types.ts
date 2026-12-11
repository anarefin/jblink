/**
 * Shared types for the Jblink Test Console.
 *
 * Every call the UI makes goes through the same-origin proxy at /api/jblink/** (the backend
 * has CORS disabled). The browser never sees real secrets: it names a *credential profile*
 * and the server attaches the matching header.
 */

/** Which credential the proxy attaches to a request. */
export type Credential =
  | 'master' // X-Jblink-Key: tenant master key (full access)
  | 'apikey' // X-Jblink-Key: an API key you created (limited by its scopes)
  | 'invalid' // X-Jblink-Key: a deliberately wrong master key → 401
  | 'platform' // X-Platform-Key: platform admin key (/admin/**, /backup)
  | 'metrics' // Authorization: Bearer <metrics token> (/metrics)
  | 'none'; // no credential at all → 401 on protected routes

export type HttpMethod = 'GET' | 'POST' | 'PUT' | 'PATCH' | 'DELETE';

export interface FormPart {
  key: string;
  type: 'text' | 'file';
  value?: string;
  /** For file parts: a URL under /public (e.g. /samples/recon-statement.csv) or a File object. */
  src?: string;
  file?: File;
}

/** A request as the UI builds it. Strings may contain {{variables}} before resolution. */
export interface ApiRequest {
  method: HttpMethod;
  /** Backend path incl. query, e.g. "/ledgers?limit=10". */
  path: string;
  credential: Credential;
  headers?: Record<string, string>;
  contentType?: string;
  /** Raw body text (JSON or anything — malformed bodies are allowed on purpose). */
  body?: string;
  /** Multipart / urlencoded parts. */
  form?: FormPart[];
}

export interface ApiResult {
  request: ApiRequest;
  status: number;
  statusText: string;
  ok: boolean;
  /** Lower-cased response headers. */
  headers: Record<string, string>;
  /** Parsed JSON when possible, otherwise the text. */
  body: unknown;
  text: string;
  /** Backend round-trip measured by the proxy (ms). */
  durationMs: number;
  at: string;
  /** Set when the proxy itself could not reach the backend. */
  networkError?: string;
}

/** Error envelope fields every Jblink error carries in some shape. */
export interface ErrorDetail {
  code: string;
  message: string;
  details?: unknown;
}

/* ----------------------------- scenario catalog ----------------------------- */

export interface CatalogRequest {
  id: string; // "05.03"
  folder: string; // "05"
  name: string; // original Postman name, e.g. "NEG 409 TXN_IDEMPOTENCY_MISMATCH ..."
  title: string; // name without the NEG prefix
  kind: 'happy' | 'unhappy';
  method: HttpMethod;
  path: string;
  credential: Credential;
  headers: Record<string, string>;
  contentType?: string;
  raw?: string;
  form?: FormPart[];
  expect: { status: number[]; code?: string };
  captures: string[];
  prerequest?: string;
  test?: string;
  checks: string[];
}

export interface CatalogFolder {
  id: string;
  name: string;
  fullName: string;
  deps: string[];
  requests: CatalogRequest[];
}

export interface Catalog {
  collection: { prerequest: string; test: string; variables: Record<string, string> };
  folders: CatalogFolder[];
}

export interface TestOutcome {
  name: string;
  passed: boolean;
  error?: string;
}

export type ScenarioStatus = 'idle' | 'running' | 'passed' | 'failed' | 'skipped';

export interface ScenarioRun {
  id: string;
  status: ScenarioStatus;
  result?: ApiResult;
  tests: TestOutcome[];
  /** Human-readable reason (e.g. missing variables, rate-limited). */
  note?: string;
  at: string;
}
