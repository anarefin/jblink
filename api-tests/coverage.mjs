// Fails when a controller endpoint has no request in the Postman collection.
//
// Reads every @RestController under src/main/java/com/jblink/ledger/web, joins class-level @RequestMapping with
// each @Get/@Post/@Put/@Patch/@Delete/@RequestMapping method, and matches the result (method,
// path template, and the consumes media type when one is declared) against the collection's
// requests. Exit code 1 lists the uncovered endpoints.
import { readFileSync, readdirSync, statSync } from 'node:fs';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = join(dirname(fileURLToPath(import.meta.url)), '..');
const controllersDir = join(root, 'src/main/java/com/jblink/ledger/web');
const collectionPath = process.argv[2] ?? join(root, 'docs/postman/jblink.postman_collection.json');

// Endpoints the suite deliberately does not call: the servlet error page is reached only
// through other failures.
const IGNORED = new Set(['LedgerErrorController']);

function javaFiles(dir) {
  return readdirSync(dir).flatMap((name) => {
    const p = join(dir, name);
    return statSync(p).isDirectory() ? javaFiles(p) : p.endsWith('.java') ? [p] : [];
  });
}

const MAPPING = /@(Get|Post|Put|Patch|Delete|Request)Mapping\b(\(([^)]*)\))?/g;

function annotationPath(args) {
  if (!args) return '';
  const named = args.match(/(?:value|path)\s*=\s*"([^"]*)"/);
  if (named) return named[1];
  const positional = args.match(/^\s*"([^"]*)"/);
  return positional ? positional[1] : '';
}

function annotationConsumes(args) {
  const m = args?.match(/consumes\s*=\s*MediaType\.([A-Z_]+)_VALUE/);
  if (!m) return null;
  return { MULTIPART_FORM_DATA: 'formdata', APPLICATION_FORM_URLENCODED: 'urlencoded', APPLICATION_JSON: 'raw' }[m[1]] ?? null;
}

function endpoints() {
  const out = [];
  for (const file of javaFiles(controllersDir)) {
    const src = readFileSync(file, 'utf8');
    if (!/@RestController|@Controller\b/.test(src)) continue;
    const name = file.split('/').pop().replace('.java', '');
    if (IGNORED.has(name)) continue;
    const classIdx = src.search(/\bclass\s+\w+/);
    let base = '';
    for (const m of src.matchAll(MAPPING)) {
      if (m.index < classIdx) {
        if (m[1] === 'Request') base = annotationPath(m[3]);
        continue;
      }
      if (m[1] === 'Request') continue; // method-level @RequestMapping without a verb is not used here
      out.push({
        controller: name,
        method: m[1].toUpperCase(),
        path: (base + annotationPath(m[3])).replace(/\/$/, '') || '/',
        consumes: annotationConsumes(m[3]),
      });
    }
  }
  return out;
}

function requests(items, acc = []) {
  for (const it of items) {
    if (it.item) requests(it.item, acc);
    else {
      const r = it.request;
      const raw = typeof r.url === 'string' ? r.url : r.url.raw;
      const path = raw.replace('{{base_url}}', '').split('?')[0] || '/';
      acc.push({ name: it.name, method: r.method, path, mode: r.body?.mode ?? null });
    }
  }
  return acc;
}

function templateRegex(path) {
  const escaped = path.replace(/[.*+?^$()|[\]\\]/g, '\\$&').replace(/\{[^}]+\}/g, '[^/]+');
  return new RegExp(`^${escaped}$`);
}

const collection = JSON.parse(readFileSync(collectionPath, 'utf8'));
const reqs = requests(collection.item);
const eps = endpoints();
const missing = eps.filter((ep) => {
  const re = templateRegex(ep.path);
  // Postman variables stand in for path segments, e.g. /ledgers/{{ledger_id}} or /{{bal_alice}}/metadata.
  return !reqs.some(
    (r) => r.method === ep.method && re.test(r.path) && (!ep.consumes || ep.consumes === r.mode),
  );
});

console.log(`coverage: ${eps.length - missing.length}/${eps.length} endpoints have a request in ${collectionPath.replace(root + '/', '')}`);
if (missing.length) {
  for (const ep of missing) {
    console.error(`  MISSING ${ep.method} ${ep.path}${ep.consumes ? ` (${ep.consumes})` : ''}  [${ep.controller}]`);
  }
  process.exit(1);
}
