// Runs the Jblink Postman collection with Newman.
//
//   node run.mjs                         # every folder, in order
//   node run.mjs --folder 07,16          # those folders plus the folders they depend on
//   node run.mjs --base-url https://host:8443 --env path/to/env.json --max-ms 5000
//   node run.mjs --ssl-client-cert c.pem --ssl-client-key c-key.pem --ssl-extra-ca-certs ca.pem
//
// The ledger accepts only mTLS callers (through Envoy, https://localhost:8443). Newman presents a
// client certificate: by default dev-certs/console.pem (spiffe://jblink.local/console, every
// role), made by scripts/dev-certs.sh, and trusts the dev CA (dev-certs/ca.pem).
//
// Waits for /actuator/health/readiness first (docker compose's ledger service has no
// healthcheck, so `up --wait` returns before Spring is ready). Writes cli, JUnit and HTML
// reports to build/reports/newman/. Exit code 1 when any assertion or request fails.
import { readFileSync, mkdirSync, existsSync } from 'node:fs';
import { request as httpsRequest } from 'node:https';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';
import { parseArgs } from 'node:util';
import newman from 'newman';

const here = dirname(fileURLToPath(import.meta.url));
const root = join(here, '..');
const postmanDir = join(root, 'docs/postman');

const { values: opts } = parseArgs({
  options: {
    folder: { type: 'string', multiple: true },
    'base-url': { type: 'string' },
    env: { type: 'string', default: join(postmanDir, 'jblink-local.postman_environment.json') },
    'max-ms': { type: 'string' },
    'ready-timeout': { type: 'string', default: '120' },
    'report-dir': { type: 'string', default: join(root, 'build/reports/newman') },
    'ssl-client-cert': { type: 'string', default: join(root, 'dev-certs/console.pem') },
    'ssl-client-key': { type: 'string', default: join(root, 'dev-certs/console-key.pem') },
    'ssl-extra-ca-certs': { type: 'string', default: join(root, 'dev-certs/ca.pem') },
  },
});

for (const f of ['ssl-client-cert', 'ssl-client-key', 'ssl-extra-ca-certs']) {
  if (!existsSync(opts[f])) {
    console.error(`--${f}: ${opts[f]} not found. Run scripts/dev-certs.sh from the repository root first.`);
    process.exit(2);
  }
}
const tls = {
  cert: readFileSync(opts['ssl-client-cert']),
  key: readFileSync(opts['ssl-client-key']),
  ca: readFileSync(opts['ssl-extra-ca-certs']),
};

const collection = JSON.parse(readFileSync(join(postmanDir, 'jblink.postman_collection.json'), 'utf8'));
const deps = JSON.parse(readFileSync(join(here, 'folders.json'), 'utf8'));
const folderNames = collection.item.map((f) => f.name);
const numberOf = (name) => name.slice(0, 2);

function resolveFolders(requested) {
  const wanted = new Set();
  const visit = (num) => {
    if (wanted.has(num)) return;
    if (!(num in deps)) throw new Error(`unknown folder '${num}'; choose from: ${folderNames.join(', ')}`);
    wanted.add(num);
    deps[num].forEach(visit);
  };
  // Split comma lists, except a full folder name that itself contains a comma ("08 Bulk, refunds").
  const selections = requested.flatMap((s) => (folderNames.includes(s) ? [s] : s.split(',')));
  for (const sel of selections.map((s) => s.trim()).filter(Boolean)) {
    // Accept "7", "07" or a folder name prefix such as "07 Inflight".
    const byName = folderNames.find((n) => n.toLowerCase().startsWith(sel.toLowerCase()) && sel.length > 2);
    visit(byName ? numberOf(byName) : sel.padStart(2, '0'));
  }
  // Newman runs folders in the order given; keep collection order so seeds run first.
  return folderNames.filter((n) => wanted.has(numberOf(n)));
}

const env = JSON.parse(readFileSync(opts.env, 'utf8'));
const envValue = (key) => env.values.find((v) => v.key === key && v.enabled !== false)?.value;
const baseUrl = opts['base-url'] ?? envValue('base_url');

// GET with the client certificate; resolves to the status code (0 when unreachable).
function probe(url) {
  return new Promise((resolve) => {
    const req = httpsRequest(url, { ...tls, timeout: 3000 }, (res) => {
      res.resume();
      resolve(res.statusCode ?? 0);
    });
    req.on('timeout', () => req.destroy());
    req.on('error', () => resolve(0));
    req.end();
  });
}

async function waitForReady() {
  const deadline = Date.now() + Number(opts['ready-timeout']) * 1000;
  const url = `${baseUrl}/actuator/health/readiness`;
  for (;;) {
    const status = await probe(url);
    if (status >= 200 && status < 300) return;
    if (Date.now() > deadline) throw new Error(`${url} not ready after ${opts['ready-timeout']}s`);
    await new Promise((r) => setTimeout(r, 1000));
  }
}

let folders = [];
try {
  folders = opts.folder?.length ? resolveFolders(opts.folder) : [];
} catch (e) {
  console.error(e.message);
  process.exit(2);
}
const reportDir = opts['report-dir'];
mkdirSync(reportDir, { recursive: true });
const stamp = folders.length ? folders.map(numberOf).join('-') : 'all';

await waitForReady();
console.log(`Newman: ${folders.length ? folders.join(' | ') : 'all folders'} against ${baseUrl}`);

const envVar = [];
if (opts['base-url']) envVar.push({ key: 'base_url', value: opts['base-url'] });
if (opts['max-ms']) envVar.push({ key: 'max_ms', value: opts['max-ms'] });

newman
  .run({
    collection,
    environment: opts.env,
    envVar,
    folder: folders.length ? folders : undefined,
    workingDir: postmanDir, // resolves recon-statement.csv for the multipart upload
    // mTLS: the client certificate for every request, and the dev CA that signed Envoy's.
    sslClientCert: opts['ssl-client-cert'],
    sslClientKey: opts['ssl-client-key'],
    sslExtraCaCerts: opts['ssl-extra-ca-certs'],
    timeoutRequest: 30000,
    reporters: ['cli', 'junit', 'htmlextra'],
    reporter: {
      cli: { noSuccessAssertions: false },
      junit: { export: join(reportDir, `jblink-${stamp}.xml`) },
      htmlextra: {
        export: join(reportDir, `jblink-${stamp}.html`),
        title: 'Jblink API tests',
        browserTitle: 'Jblink API tests',
        // The metrics bearer token travels in a header; keep it out of the report.
        skipHeaders: 'Authorization',
        skipSensitiveData: false,
      },
    },
  })
  .on('done', (err, summary) => {
    if (err) {
      console.error(err);
      process.exitCode = 1;
      return;
    }
    const failures = summary.run.failures.length;
    console.log(`Reports: ${join(reportDir, `jblink-${stamp}.{html,xml}`).replace(root + '/', '')}`);
    process.exitCode = failures || summary.error ? 1 : 0; // let the cli reporter print its summary
  });
