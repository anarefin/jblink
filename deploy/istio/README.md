# Istio production reference

This folder is a **reference** for running the ledger on Kubernetes with Istio. The production
platform is not decided yet; these files show what the ledger expects from it. They are not used
locally: **local development runs only with docker compose**, where Envoy
([ops/envoy/envoy.yaml](../../ops/envoy/envoy.yaml)) plays the sidecar's part and
`scripts/dev-certs.sh` plays the certificate authority's.

## The idea in one paragraph

The ledger has no passwords or API keys. Every caller proves who it is with a client certificate
(mutual TLS, "mTLS"). The certificate carries a SPIFFE ID such as
`spiffe://cluster.local/ns/jblink/sa/api-gateway`. The proxy in front of the ledger (Istio's
sidecar here, Envoy in docker compose) checks the certificate and passes the SPIFFE ID to the
ledger in the `X-Forwarded-Client-Cert` header. The ledger trusts that header only from the proxy's
address (`JBLINK_TRUSTED_PROXY_CIDRS`) and turns the SPIFFE ID into roles (`ledger.security.callers`).

## The files

| File | What it does, in plain words |
|---|---|
| `peer-authentication.yaml` | Turns on **STRICT** mTLS for the `jblink` namespace: a connection without a valid workload certificate is refused. |
| `authorization-policy.yaml` | An allow-list: only the listed principals (for example `cluster.local/ns/jblink/sa/api-gateway`) may call the ledger at all. Add one line per calling service account. |
| `envoy-filter-xfcc.yaml` | Tells the ledger's sidecar to replace any `X-Forwarded-Client-Cert` the caller sent with its own, holding the verified caller URI (`SANITIZE_SET`, `uri: true`). Without it a caller could claim someone else's identity. |
| `network-policy.yaml` | Default deny at the network level, then: only the API gateway may open connections to the ledger, and every pod may reach DNS and istiod. Add rules for Postgres, Redis and so on. |

## What the ledger needs to be told

- `ledger.security.callers`: the SPIFFE IDs and their roles (`poster`, `reader`, `admin`,
  `ops_recon`). In production the IDs look like `spiffe://cluster.local/ns/jblink/sa/api-gateway`.
- `JBLINK_TRUSTED_PROXY_CIDRS`: where the sidecar connects from (inside the pod).
- `JBLINK_TIMEZONE`: the business timezone (default UTC).

Apply with `kubectl apply -f deploy/istio/` once the namespace, the ledger Deployment (label
`app: jblink-ledger`) and the gateway (service account `api-gateway`, label `app: api-gateway`)
exist.
