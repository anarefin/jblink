/** {{variable}} substitution, Postman-style. Unknown variables are left in place and reported. */

const VAR = /\{\{\s*([\w.$-]+)\s*\}\}/g;

export function resolve(text: string, vars: Record<string, string | undefined>): string {
  return text.replace(VAR, (whole, name: string) => {
    const v = vars[name];
    return v === undefined || v === '' ? whole : v;
  });
}

export function missingVars(text: string | undefined, vars: Record<string, string | undefined>): string[] {
  if (!text) return [];
  const out = new Set<string>();
  for (const m of text.matchAll(VAR)) if (!vars[m[1]]) out.add(m[1]);
  return [...out];
}

export function prettyJson(text: string | undefined): string {
  if (!text) return '';
  try {
    return JSON.stringify(JSON.parse(text), null, 2);
  } catch {
    return text;
  }
}
