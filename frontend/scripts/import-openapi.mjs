// Extracts a compact endpoint index (method, path, summary, tag, params) from the snapshotted
// OpenAPI contract (openapi/jblink-openapi.json; refresh it with `npm run gen:openapi`, which fetches
// it through Envoy over mTLS with the dev certificates) so the Request Console can autocomplete. Re-run with `npm run gen`.
import { readFileSync, writeFileSync } from 'node:fs';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';

const here = dirname(fileURLToPath(import.meta.url));

const doc = JSON.parse(
  readFileSync(join(here, '..', 'openapi/jblink-openapi.json'), 'utf8'),
);

const endpoints = [];
for (const [path, ops] of Object.entries(doc.paths ?? {})) {
  for (const [method, op] of Object.entries(ops)) {
    if (!['get', 'post', 'put', 'patch', 'delete'].includes(method)) continue;
    endpoints.push({
      method: method.toUpperCase(),
      path,
      summary: op.summary ?? op.description?.split('\n')[0] ?? '',
      tag: op.tags?.[0] ?? '',
      params: (op.parameters ?? []).map((p) => ({ name: p.name, in: p.in, required: !!p.required })),
      hasBody: !!op.requestBody,
    });
  }
}
endpoints.sort((a, b) => a.path.localeCompare(b.path) || a.method.localeCompare(b.method));
const out = join(here, '..', 'src/lib/endpoints.generated.json');
writeFileSync(out, JSON.stringify(endpoints, null, 2) + '\n');
console.log(`endpoints: ${endpoints.length} -> ${out}`);
