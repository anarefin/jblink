import type { ErrorDetail } from './types';

/**
 * Jblink uses several error envelopes (see ledger-common/.../exception/ErrorEnvelope.java):
 *   standard  {"error": "...", "error_detail": {code, message, details}}
 *   legacy    {"errors": {...field errors}, "error_detail": {...}}   (ledgers, balances, accounts, txns)
 *   bare      {"code", "message", "details", "error_detail"?}          (no Jblink route since hooks were removed)
 *   nested    {"error": {code, message, ...}}                           (backup)
 * This normalises all of them.
 */
export interface ParsedError {
  shape: 'standard' | 'legacy' | 'bare' | 'nested' | 'unknown';
  detail?: ErrorDetail;
  fieldErrors?: Record<string, unknown>;
  message?: string;
}

export function parseError(body: unknown): ParsedError | undefined {
  if (!body || typeof body !== 'object' || Array.isArray(body)) return undefined;
  const b = body as Record<string, unknown>;
  const ed = b.error_detail as ErrorDetail | undefined;
  if (b.errors && typeof b.errors === 'object') {
    return { shape: 'legacy', detail: ed, fieldErrors: b.errors as Record<string, unknown>, message: ed?.message };
  }
  if (typeof b.error === 'string') return { shape: 'standard', detail: ed, message: b.error };
  if (b.error && typeof b.error === 'object') {
    const e = b.error as Record<string, unknown>;
    return {
      shape: 'nested',
      detail: ed ?? { code: String(e.code ?? ''), message: String(e.message ?? ''), details: e.details },
      message: String(e.message ?? ''),
    };
  }
  if (typeof b.code === 'string' && 'message' in b) {
    return { shape: 'bare', detail: ed ?? { code: b.code, message: String(b.message), details: b.details }, message: String(b.message) };
  }
  if (ed) return { shape: 'standard', detail: ed, message: ed.message };
  return undefined;
}
