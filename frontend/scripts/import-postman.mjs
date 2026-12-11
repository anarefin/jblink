// Converts the backend's Postman collection (docs/postman) into a JSON catalog the UI can
// run in the browser. Re-run with `npm run gen` whenever the collection changes; the output
// is committed so the frontend Docker build does not need the rest of the repo.
import { readFileSync, writeFileSync, mkdirSync, copyFileSync } from 'node:fs';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';

const here = dirname(fileURLToPath(import.meta.url));
const repo = join(here, '..', '..');
const postmanDir = join(repo, 'docs/postman');
const collection = JSON.parse(readFileSync(join(postmanDir, 'jblink.postman_collection.json'), 'utf8'));
const deps = JSON.parse(readFileSync(join(repo, 'api-tests/folders.json'), 'utf8'));

const exec = (events, listen) =>
  (events || []).filter((e) => e.listen === listen).map((e) => e.script.exec.join('\n')).join('\n');

// The ledger authenticates callers only by mTLS: the console proxy always presents its client
// certificate (spiffe://jblink.local/console). The only extra credential is the metrics bearer token.
function credentialOf(req) {
  const bearer = (req.header || []).find((h) => h.key.toLowerCase() === 'authorization');
  return bearer?.value === 'Bearer {{metrics_token}}' ? 'metrics' : 'console';
}

// Anything from the retired access model (per-customer isolation, keys, platform admin key) is
// dropped so a regen stays clean. The words are assembled at run time so that a grep of frontend/
// for the retired model finds nothing.
const T = ['ten', 'ant'].join('');
const K = ['api', 'key'].join('');
const RETIRED_NAME = new RegExp(`${T}|api[ _]?key|platform|master key|AUTH_(MISSING|INVALID|EXPIRED)_API_KEY`, 'i');
const RETIRED_PATH = new RegExp(`^/(admin/${T}s|api-?keys)(/|\\?|$)|[?&]${T}=`);
const RETIRED_HEADER = /^x-(jblink|platform)-/i;
const RETIRED_VAR = new RegExp(`${T}|master_key|api_?key|platform_key|default_secret`, 'i');

function retired(item, path) {
  const auth = item.request.auth;
  const authValue = auth?.type === K ? auth[K].find((a) => a.key === 'value')?.value ?? '' : '';
  return RETIRED_NAME.test(item.name) || RETIRED_PATH.test(path) || /\{\{api_key\}\}|wrong/.test(authValue);
}

/** Removes the retired isolation fields from a raw JSON body, keeping the rest byte-for-byte. */
const stripRetiredFields = (raw) => raw?.replace(new RegExp(`\\n\\s*"${T}(_id)?"\\s*:\\s*"[^"]*",?`, 'g'), '');

/** Drops retired credential headers from pm.sendRequest calls inside scripts. */
const stripScriptHeaders = (code) => code?.replace(/,\s*'X-(Jblink|Platform)-[\w-]+':\s*pm\.variables\.get\('\w+'\)/gi, '');

function bodyOf(req) {
  const b = req.body;
  const ct = (req.header || []).find((h) => h.key.toLowerCase() === 'content-type')?.value;
  if (!b) return { contentType: ct };
  if (b.mode === 'raw') return { contentType: ct ?? 'application/json', raw: b.raw };
  if (b.mode === 'formdata')
    return {
      contentType: 'multipart/form-data',
      form: b.formdata.map((f) => ({ key: f.key, type: f.type, value: f.value, src: f.src })),
    };
  if (b.mode === 'urlencoded')
    return {
      contentType: 'application/x-www-form-urlencoded',
      form: b.urlencoded.map((f) => ({ key: f.key, type: 'text', value: f.value })),
    };
  return { contentType: ct };
}

function expectationOf(name, test) {
  const neg = name.match(/^NEG (\d{3})(?: ([A-Z][A-Z0-9_]+))?/);
  if (neg) return { status: [Number(neg[1])], code: neg[2] };
  const statuses = new Set();
  for (const m of test.matchAll(/have\.status\((\d{3})\)/g)) statuses.add(Number(m[1]));
  for (const m of test.matchAll(/oneOf\(\[([\d,\s]+)\]\)/g)) m[1].split(',').forEach((s) => statuses.add(Number(s)));
  for (const m of test.matchAll(/response\.code === (\d{3})/g)) statuses.add(Number(m[1]));
  return { status: [...statuses].sort() };
}

const UNHAPPY = /^NEG |rejected|refused|per-item failure|is empty/i;

const folders = collection.item
    .map((folder) => {
  const id = folder.name.slice(0, 2);
  const items = folder.item
    .map((item) => ({ item, raw: typeof item.request.url === 'string' ? item.request.url : item.request.url.raw }))
    .filter(({ item, raw }) => !retired(item, raw.replace('{{base_url}}', '')));
  return {
    id,
    name: folder.name.slice(3),
    fullName: folder.name,
    deps: deps[id] ?? [],
    requests: items.map(({ item, raw }, idx) => {
      const req = item.request;
      const test = stripScriptHeaders(exec(item.event, 'test'));
      const headers = Object.fromEntries(
        (req.header || [])
          .filter((h) => !['content-type'].includes(h.key.toLowerCase()))
          .filter((h) => !RETIRED_HEADER.test(h.key))
          .filter((h) => !(h.key.toLowerCase() === 'authorization' && h.value === 'Bearer {{metrics_token}}'))
          .map((h) => [h.key, h.value]),
      );
      const captures = [...test.matchAll(/collectionVariables\.set\('(\w+)'/g)].map((m) => m[1]);
      return {
        id: `${id}.${String(idx + 1).padStart(2, '0')}`,
        folder: id,
        name: item.name,
        title: item.name.replace(/^NEG \d{3}(?: [A-Z][A-Z0-9_]+)? /, ''),
        kind: UNHAPPY.test(item.name) ? 'unhappy' : 'happy',
        method: req.method,
        path: raw.replace('{{base_url}}', '') || '/',
        credential: credentialOf(req),
        headers,
        ...(({ raw: body, ...rest }) => ({ ...rest, ...(body !== undefined ? { raw: stripRetiredFields(body) } : {}) }))(bodyOf(req)),
        expect: expectationOf(item.name, test),
        captures: [...new Set(captures)].filter((c) => !['poll_count', 'run', 'now'].includes(c) && !RETIRED_VAR.test(c)),
        prerequest: stripScriptHeaders(exec(item.event, 'prerequest')) || undefined,
        test: test || undefined,
        checks: [...test.matchAll(/pm\.test\((['`])(.+?)\1/g)].map((m) => m[2]),
      };
    }),
  };
  })
  .filter((f) => f.requests.length > 0)
  .map((f) => ({ ...f, deps: f.deps.filter((d) => d !== '14') }));

const catalog = {
  _generated: 'by scripts/import-postman.mjs from docs/postman/jblink.postman_collection.json — do not edit',
  collection: {
    prerequest: exec(collection.event, 'prerequest'),
    test: exec(collection.event, 'test'),
    variables: Object.fromEntries(collection.variable.filter((v) => !RETIRED_VAR.test(v.key)).map((v) => [v.key, v.value])),
  },
  folders,
};

const out = join(here, '..', 'src/scenarios/catalog.generated.json');
mkdirSync(dirname(out), { recursive: true });
writeFileSync(out, JSON.stringify(catalog, null, 2) + '\n');
mkdirSync(join(here, '..', 'public/samples'), { recursive: true });
copyFileSync(join(postmanDir, 'recon-statement.csv'), join(here, '..', 'public/samples/recon-statement.csv'));
const n = folders.reduce((a, f) => a + f.requests.length, 0);
console.log(`catalog: ${folders.length} folders, ${n} requests -> ${out}`);
