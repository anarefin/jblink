# Jblink API Reference

`index.html` is the developer-facing API reference for Jblink. It is a single self-contained page: open it in a browser, or host it as a static file.

## Files

| File | Purpose |
|---|---|
| `index.html` | Built output. Do not edit by hand. |
| `template.html` | Page layout, styles, guide pages (including the mTLS authentication guide) and the renderer, which generates the mTLS code examples. |
| `data/a.json` | Ledgers, Balances, Balance monitors, Metadata |
| `data/b.json` | Transactions, Inflight |
| `data/c.json` | Reconciliation, Events, System, Administration (`/admin`: chain verification, exports, self-reconciliation) |
| `SCHEMA.md` | The shape of an endpoint entry in `data/*.json`. |
| `build.mjs` | Merges template + data into `index.html` and runs checks. |

## Rebuild

```sh
node docs/documentation/build.mjs
```

The build lists any problems and exits with code 1 if it finds one. It checks that:

- every operation in `frontend/openapi/jblink-openapi.json` has a page
- the error catalogue matches `ErrorCode.java`
- no entry is missing a required key, every non-public entry names a known role (`poster`, `reader`, `ops_recon`, `admin`), no slug is duplicated and no internal link is broken

When an endpoint changes, edit its entry in `data/*.json` (or a guide in `template.html`), rebuild, and commit `index.html` with the change.
