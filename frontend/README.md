# Jblink test console

A Next.js 16 app for exploring and testing every Jblink ledger API, built so that someone with no ledger background can use it. How to run it is in the [root README](../README.md#test-console-ui-frontend).

## How it is built

| Piece | Where |
|---|---|
| Same-origin proxy to the backend. It attaches the credential named in the `x-ui-cred` header. | `src/app/api/jblink/[[...path]]/route.ts`, `src/lib/server/backend.ts` |
| Backend and tenant discovery (health, readiness, default tenant, search on/off) | `src/app/api/ui/bootstrap/route.ts` |
| Test scenarios: the backend's Postman collection, converted to JSON | `scripts/import-postman.mjs` → `src/scenarios/catalog.generated.json` |
| A small in-browser Newman that runs the collection's own pre-request and test scripts | `src/lib/pm-runtime.ts`, `src/lib/runner.ts` |
| Feature pages, each generated from a declarative spec | `src/features/*.ts` (exemplar: `ledgers.ts`) → `src/components/feature/FeaturePage.tsx` |
| Spec-driven forms (help text, examples, entity dropdowns, filter builder, "Send anyway") | `src/components/api/EndpointForm.tsx` |
| Plain-English text: error hints, glossary, scenario explanations, tutorials | `src/lib/errorHints.ts`, `src/content/**` |
| Client state: credential, variables, ids it has seen, scenario results (persisted in localStorage) | `src/lib/store.ts` |

## Adding or changing things

- **New endpoint:** add an `EndpointSpec` to the feature's file in `src/features/`. Scenarios in the catalog match it automatically by method and path.
- **New test scenario:** add it to `docs/postman/jblink.postman_collection.json` (follow the `NEG <status> <CODE> …` naming), then run `npm run gen`.
- **New error code:** add a hint in `src/lib/errorHints.ts`.

## Checks

```sh
npm run typecheck && npm run lint && npm run build
npm run e2e        # needs the backend and the console running (E2E_BASE_URL, default http://localhost:3001)
```
