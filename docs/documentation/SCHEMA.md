# Endpoint data schema (one JSON file per batch: a JSON array of endpoint objects)

Audience: EXTERNAL integrators calling Jblink over HTTP. Write like a professional API reference
(Stripe / Mintlify style): precise, plain, short. Never mention internal class names, DB, docker,
env vars or Java internals. Never write the word "blnk" (any case) — product is "Jblink".

Text fields support only inline code via backticks: `like_this`. No HTML, no markdown links.

```jsonc
{
  "group": "Ledgers",                 // sidebar group, exactly as assigned in your brief
  "slug": "create-ledger",            // kebab-case, unique, used as URL hash
  "title": "Create ledger",           // sentence case, verb first
  "method": "POST",                   // GET|POST|PUT|PATCH|DELETE
  "path": "/ledgers/{id}",            // path template exactly as the server routes it
  "summary": "Create a ledger to group balances.",   // one line, shown under H1
  "description": "1-4 sentences: what it does, side effects, when to use it.",
  "auth": "mtls",                     // mtls (caller identified by its client certificate) | public (no role)
  "role": "poster",                   // role the caller's SPIFFE ID needs: poster | reader | ops_recon | admin; null when public
  "path_params":  [Param],
  "query_params": [Param],
  "body": [Param],                    // [] when no body
  "body_type": "application/json",    // or "multipart/form-data" etc; omit for json
  "response": {
    "status": 201,
    "description": "Returns the created Ledger object.",
    "fields": [Param]                 // every response field, nested via children
  },
  "examples": {
    "request": {                      // ONE realistic request used to generate cURL/Node/Python/Java
      "path": "/ledgers/ldg_01a2...",// concrete path with real-looking ids
      "query": "?limit=10",          // optional, "" if none
      "body": { }                     // JSON body object, or null
    },
    "responses": [                    // success FIRST, then 1-3 consequential errors
      { "status": 201, "body": { } },
      { "status": 400, "body": { "error": "...", "error_detail": {"code":"...","message":"...","details":null} } }
    ]
  },
  "errors": [ { "status": 404, "code": "LGR_NOT_FOUND", "when": "No ledger with this id." } ],
  "callouts": [ { "type": "note|warning|tip", "text": "..." } ],
  "related": ["get-ledger", "create-balance"]   // slugs (may be in other batches; see slug list)
}
```

Param:
```jsonc
{ "name": "precision", "type": "integer", "required": false, "default": "1",
  "enum": ["FIFO","LIFO","PROPORTIONAL"],   // optional
  "description": "…", "children": [Param] } // children for objects / arrays of objects
```
Types: string, integer, number (decimal), boolean, object, array<string>, array<object>,
string (date-time), string (date).

## Rules
- Derive every field, default, limit, status and error code from the Java source (controller, DTO,
  validator, service) — NOT from memory. Required = what the validator actually enforces.
- Example bodies: obtain REAL responses by calling the running local server (see your brief) and
  paste them (you may shorten long arrays to 1-2 items). Errors too: trigger them for real where
  cheap. If a call cannot be made, build the example from the response DTO.
- Errors in examples use the exact envelope the endpoint really returns.
- Cover every endpoint in your list; one object per endpoint, in sidebar order.
- Write the file, then validate it parses: `node -e 'JSON.parse(require("fs").readFileSync(F))'`.
