# API tests (Newman)

Runs [`docs/postman/jblink.postman_collection.json`](../docs/postman/jblink.postman_collection.json)
headless against a running Jblink. Every controller endpoint has at least one request, and most have
negative cases (400 / 401 / 403 / 404 / 409) too.

## Run

```sh
./gradlew apiTestStack apiTest                 # start docker compose, then run every folder
./gradlew apiTest                              # stack already running
./gradlew apiTest -PapiFolder=07               # one folder + the folders it depends on
./gradlew apiTest -PapiFolder=07,16            # several (numbers or name prefixes)
./gradlew apiTest -PapiBaseUrl=https://host:8443 -PapiEnv=path/to/env.json -PapiMaxMs=5000
./gradlew apiTest -PapiClientCert=dev-certs/admin.pem -PapiClientKey=dev-certs/admin-key.pem
./gradlew apiTestCoverage                      # only the endpoint coverage check
```

The ledger accepts only callers that present a client certificate (mTLS, through Envoy on
https://localhost:8443). Newman presents `dev-certs/console.pem` (SPIFFE ID
`spiffe://jblink.local/console`, roles admin, poster, reader and ops_recon) and trusts
`dev-certs/ca.pem`; `scripts/dev-certs.sh` makes them (`apiTestStack` runs it). Override with
`-PapiClientCert`, `-PapiClientKey` and `-PapiCaCert`, or `node run.mjs --ssl-client-cert ...
--ssl-client-key ... --ssl-extra-ca-certs ...`.

Needs Node.js 20+ and npm on `PATH`. `apiTest` runs `npm ci` and the coverage check first. It is
not part of `check` because it needs the stack. Without Gradle: `cd api-tests && npm ci && node run.mjs --folder 07`.

Reports go to `build/reports/newman/jblink-<folders>.html` (htmlextra) and `.xml` (JUnit). The
`Authorization` header (the metrics bearer token) is left out of the HTML report; response bodies
stay in, so don't publish reports from a shared environment.

## Files

| File | What |
|---|---|
| `run.mjs` | Waits for `/actuator/health/readiness` (the compose `ledger` service has no healthcheck, so `up --wait` returns early), resolves folder dependencies, runs Newman with the client certificate |
| `folders.json` | Folder → folders whose collection variables it needs (e.g. `07` needs `05`, which needs `04`, ...) |
| `coverage.mjs` | Parses every `@*Mapping` under `src/main/java/com/jblink/ledger/web` and fails when one has no request in the collection (method, path template, and consumes type for the three `/reconciliation/upload` variants) |
| `package.json` | Pinned `newman` and `newman-reporter-htmlextra` |

## Conventions in the collection

- **Shared checks** (collection-level test script) run after every request: response time under
  `max_ms` (default 2000), and a JSON content type when there is a body.
- **Negative cases are named `NEG <status> [ERROR_CODE] description`**, e.g.
  `NEG 404 LGR_NOT_FOUND get unknown ledger`. The shared script reads the name and asserts the status,
  the error envelope (`error_detail {code, message, details}`, plus `error`/`errors`), and the
  code. A new negative case usually needs no test script of its own.
- Unknown ids use `{{unknown}}`, a well-formed UUIDv7 behind the right prefix (`ldg_{{unknown}}`).
- **401 budget.** `ledger.rate-limit.auth-failures` allows 20 refused credentials per minute per
  client, then answers 429. A full run spends 9, all in leaf folders (00, 14, 18, 19, 25), so
  dependency folders never spend any. Don't add 401 cases to folders 01–05. More than about two
  full runs within a minute will start failing with 429.
  The guard also holds one token per request in flight from the same address, so keep parallel
  `pm.sendRequest` bursts small (folder 21 sends 9) or they get 429 too.

## Adding an endpoint

1. Add the request to the folder for its area; chain any new id through `pm.collectionVariables`.
2. Add `NEG ...` requests for its error paths. Check the real status and code against the running app
   first, and don't adjust a test to fit a surprising response without looking into it.
3. If the folder now needs another folder's variables, update `folders.json`.
4. `./gradlew apiTest` (the coverage check fails until step 1 is done).
