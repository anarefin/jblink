/** Small helpers shared by the tutorial files. */

/** Pretty JSON body for a step request. {{vars}} inside strings are resolved at send time. */
export const json = (o: unknown) => JSON.stringify(o, null, 2);

/** Read a dot path ("a.b.0.c") from a parsed body. */
export function pick(body: unknown, path: string): unknown {
  let cur: unknown = body;
  for (const part of path.split('.')) {
    if (cur === null || cur === undefined || typeof cur !== 'object') return undefined;
    cur = (cur as Record<string, unknown>)[part];
  }
  return cur;
}

/** Minor units -> "750.00 USD". precision 100 means 2 decimals. */
export function money(minor: unknown, precision: unknown = 100, currency: unknown = 'USD'): string {
  const n = Number(minor);
  const p = Number(precision) || 100;
  if (!Number.isFinite(n)) return '?';
  const decimals = Math.max(0, Math.round(Math.log10(p)));
  return `${(n / p).toFixed(decimals)} ${currency ?? ''}`.trim();
}

/** The error code of a Jblink error body, if any. */
export function errCode(body: unknown): string | undefined {
  const c = pick(body, 'error_detail.code');
  return typeof c === 'string' ? c : undefined;
}

/** Short form of a long id, for prose: "bln_01a2…ff81". */
export function short(id: unknown): string {
  const s = String(id ?? '');
  return s.length > 16 ? `${s.slice(0, 10)}…${s.slice(-4)}` : s;
}
