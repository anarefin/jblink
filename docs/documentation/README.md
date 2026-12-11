# Jblink API Reference

`index.html` is the developer-facing API reference for Jblink. It is a single self-contained page: open it in a browser, or host it as a static file.

## Files

| File | Purpose |
|---|---|
| `index.html` | Built output. Do not edit by hand. |
| `template.html` | Page layout, styles, guide pages and the renderer. |
| `data/a.json` | Ledgers, Balances, Balance monitors, Identities, Accounts, Metadata |
| `data/b.json` | Transactions, Inflight |
| `data/c.json` | Reconciliation, Search, Hooks, API keys, System, Platform administration |
| `SCHEMA.md` | The shape of an endpoint entry in `data/*.json`. |
| `build.mjs` | Merges template + data into `index.html` and runs checks. |

## Rebuild

```sh
node docs/documentation/build.mjs
```

The build lists any problems and exits with code 1 if it finds one. It checks that:

- every operation in `frontend/openapi/jblink-openapi.json` has a page
- the error catalogue matches `ErrorCode.java`
- no entry is missing a required key, no slug is duplicated and no internal link is broken

When an endpoint changes, edit its entry in `data/*.json` (or a guide in `template.html`), rebuild, and commit `index.html` with the change.
