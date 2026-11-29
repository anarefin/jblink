// Runs the Jblink Postman collection with Newman.
//
//   node run.mjs                         # every folder, in order
//   node run.mjs --folder 07,15          # those folders plus the folders they depend on
//   node run.mjs --base-url http://host:5001 --env path/to/env.json --max-ms 5000
//
// Waits for /actuator/health/readiness first (docker compose's ledger service has no
// healthcheck, so `up --wait` returns before Spring is ready). Writes cli, JUnit and HTML
// reports to build/reports/newman/. Exit code 1 when any assertion or request fails.
import { readFileSync, mkdirSync } from 'node:fs';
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
  },
});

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

async function waitForReady() {
  const deadline = Date.now() + Number(opts['ready-timeout']) * 1000;
  const url = `${baseUrl}/actuator/health/readiness`;
  for (;;) {
    try {
      const res = await fetch(url, { signal: AbortSignal.timeout(3000) });
      if (res.ok) return;
    } catch {
      /* not up yet */
    }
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
    timeoutRequest: 30000,
    reporters: ['cli', 'junit', 'htmlextra'],
    reporter: {
      cli: { noSuccessAssertions: false },
      junit: { export: join(reportDir, `jblink-${stamp}.xml`) },
      htmlextra: {
        export: join(reportDir, `jblink-${stamp}.html`),
        title: 'Jblink API tests',
        browserTitle: 'Jblink API tests',
        // Master keys and API keys travel in headers; keep them out of the report.
        skipHeaders: 'X-Jblink-Key,X-Platform-Key,Authorization',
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
