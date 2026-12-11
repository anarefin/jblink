# Jblink test console

A Next.js 16 app for exploring and testing every Jblink ledger API, built so that someone with no ledger background can use it. How to run it is in the [root README](../README.md#test-console-ui-frontend).

## How it is built

| Piece | Where |
|---|---|
| Same-origin proxy to the backend. It calls Envoy over mTLS with the console's client certificate (`spiffe://jblink.local/console`); the `x-ui-cred` header picks `console`, `metrics` (adds the metrics bearer token) or `none` (no certificate). | `src/app/api/jblink/[[...path]]/route.ts`, `src/lib/server/backend.ts`, `src/lib/server/mtls.ts` |
| Start-up probe (certificate files present, health, readiness) | `src/app/api/ui/bootstrap/route.ts` |
| Test scenarios: the backend's Postman collection, converted to JSON | `scripts/import-postman.mjs` → `src/scenarios/catalog.generated.json` |
| A small in-browser Newman that runs the collection's own pre-request and test scripts | `src/lib/pm-runtime.ts`, `src/lib/runner.ts` |
| Feature pages, each generated from a declarative spec | `src/features/*.ts` (exemplar: `ledgers.ts`) → `src/components/feature/FeaturePage.tsx` |
| Spec-driven forms (help text, examples, entity dropdowns, filter builder, "Send anyway") | `src/components/api/EndpointForm.tsx` |
| Plain-English text: error hints, glossary, scenario explanations, tutorials | `src/lib/errorHints.ts`, `src/content/**` |
| Client state: credential, variables, ids it has seen, scenario results (persisted in localStorage) | `src/lib/store.ts` |

## How it authenticates

The ledger accepts only callers that prove who they are with a client certificate (mTLS). Envoy (`https://localhost:8443`, `https://envoy:8443` inside compose) checks the certificate against the dev CA and forwards the caller's SPIFFE ID to the ledger, which maps it to roles (`poster`, `reader`, `admin`, `ops_recon`). This console's server acts as `spiffe://jblink.local/console` with all four roles, so the browser never holds a certificate or a key. Create the dev certificates once with `scripts/dev-certs.sh` from the repo root.

| Env var (server side) | Default (`npm run dev`) | Docker compose |
|---|---|---|
| `JBLINK_API_URL` | `https://localhost:8443` | `https://envoy:8443` |
| `JBLINK_CLIENT_CERT` | `../dev-certs/console.pem` | `/certs/console.pem` |
| `JBLINK_CLIENT_KEY` | `../dev-certs/console-key.pem` | `/certs/console-key.pem` |
| `JBLINK_CA_CERT` | `../dev-certs/ca.pem` | `/certs/ca.pem` |
| `JBLINK_PUBLIC_API_URL` (shown in copy-as-curl) | `https://localhost:8443` | `https://localhost:8443` |
| `JBLINK_METRICS_TOKEN` (only `GET /metrics`) | `ledger_metrics_dev_token` | the ledger's token |
| `JBLINK_UI_ALLOWED_HOSTS` | `localhost,127.0.0.1,[::1]` | as needed |

Relative certificate paths resolve against `frontend/`. To call the API yourself:

```sh
curl --cert dev-certs/console.pem --key dev-certs/console-key.pem --cacert dev-certs/ca.pem https://localhost:8443/ledgers
```

or import `dev-certs/<name>.p12` (password `changeit`) into a browser or Postman.

## Adding or changing things

- **New endpoint:** add an `EndpointSpec` to the feature's file in `src/features/`. Scenarios in the catalog match it automatically by method and path.
- **New test scenario:** add it to `docs/postman/jblink.postman_collection.json` (follow the `NEG <status> <CODE> …` naming), then run `npm run gen`. The importer drops anything from the retired key-based access model (credential headers, key-management and platform-admin requests), so a regen stays clean.
- **OpenAPI snapshot:** `npm run gen:openapi` fetches `/v3/api-docs` through Envoy with the dev certificates (`JBLINK_CLIENT_CERT`, `JBLINK_CLIENT_KEY`, `JBLINK_CA_CERT`) and regenerates the endpoint index.
- **New error code:** add a hint in `src/lib/errorHints.ts`.

## Checks

```sh
npm run typecheck && npm run lint && npm run build
npm run e2e        # needs the backend and the console running (E2E_BASE_URL, default http://localhost:3001)
```
