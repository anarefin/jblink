#!/usr/bin/env bash
# Jledger 19: runs the whole k6 load suite against the capped compose stack and checks the ledger
# invariants after every run. Read load-tests/README.md first.
#
#   load-tests/run-suite.sh                 # all 6 runs, about 30 minutes
#   ONLY=p2p,fee-sharded load-tests/run-suite.sh     # just these runs
#
# Hot-balance scenarios run sharded only (SHARDS shards per hot balance): the unsharded variants
# measured the Redis balance lock, not the ledger, and are no longer part of the suite.
#   DURATION=30 RATE=500 BURST_RATE=1000 load-tests/run-suite.sh   # a quick smoke of everything
#
# Output: load-tests/out/<SUITE>-<run>/ per run, then load-tests/results/<SUITE>/ (the curated,
# committable copy and summary.md, built by report.py).
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

COMPOSE=(docker compose -f docker-compose.yaml -f docker-compose.loadtest.yaml --profile monitoring --profile loadtest)
SUITE="${SUITE:-$(date +%Y-%m-%d-%H%M)}"
RATE="${RATE:-3000}"
BURST_RATE="${BURST_RATE:-6000}"
DURATION="${DURATION:-120}"
USERS="${USERS:-2000}"
CHUNK_SIZE="${CHUNK_SIZE:-20}"
SHARDS="${SHARDS:-32}"
ONLY="${ONLY:-}"
SKIP_BUILD="${SKIP_BUILD:-false}"
PROM="http://localhost:9090"
# The ledger answers only through Envoy, and only to callers with a dev client certificate.
API="https://localhost:8443"
CERTS="$ROOT/dev-certs"
export JBLINK_TRANSACTION_HASHCHAIN_ENABLED=false

log() { printf '\n\033[1m[%s] %s\033[0m\n' "$(date +%H:%M:%S)" "$*"; }

wanted() { [[ -z "$ONLY" || ",$ONLY," == *",$1,"* ]]; }

wait_healthy() {
  for _ in $(seq 1 120); do
    curl -sf --cacert "$CERTS/ca.pem" --cert "$CERTS/k6.pem" --key "$CERTS/k6-key.pem" \
      "$API/health" >/dev/null && return 0
    sleep 2
  done
  echo "the ledger did not become healthy" >&2
  exit 1
}

# Starts (or restarts) the stack. $1 = hash chain on (true/false).
start_stack() {
  export JBLINK_TRANSACTION_HASHCHAIN_ENABLED="$1"
  local build="--build"
  [[ "$SKIP_BUILD" == "true" ]] && build="--no-build"
  log "starting the capped stack (hash chain: $1)"
  "${COMPOSE[@]}" up -d "$build" postgres redis minio ledger envoy prometheus alertmanager alert-log grafana
  SKIP_BUILD=true
  wait_healthy
  # A fresh JVM is slow until the JIT has warmed up: a short unrecorded run first.
  log "warming up the JVM (30 s, not recorded)"
  k6_run "$SUITE-warmup-$(date +%s)" p2p 0 RATE=300 BURST_RATE=300 DURATION=30 USERS=200 >/dev/null 2>&1 || true
}

# k6_run <run id> <scenario> <shards> [NAME=value ...]
k6_run() {
  local run_id="$1" scenario="$2" shards="$3"
  shift 3
  # Overrides given as arguments win over the suite defaults (bash 3.2: no associative arrays).
  local envs=() kv key
  for kv in "$@"; do envs+=(-e "$kv"); done
  for kv in "RUN_ID=$run_id" "SHARDS=$shards" "RATE=$RATE" "BURST_RATE=$BURST_RATE" \
    "DURATION=$DURATION" "USERS=$USERS" "CHUNK_SIZE=$CHUNK_SIZE"; do
    key="${kv%%=*}"
    [[ " $* " == *" $key="* ]] || envs+=(-e "$kv")
  done
  mkdir -p "load-tests/out/$run_id"
  # --no-deps: never let `run` recreate the ledger with a different environment.
  "${COMPOSE[@]}" run --rm --no-deps "${envs[@]}" k6 run -q -o experimental-prometheus-rw \
    "scenarios/$scenario.js"
}

prom_query() { # prom_query <promql> <unix time>
  curl -s --get "$PROM/api/v1/query" --data-urlencode "query=$1" --data-urlencode "time=$2" |
    python3 -c 'import json,sys; r=json.load(sys.stdin)["data"]["result"]; print(r[0]["value"][1] if r else "null")'
}

# Samples what Postgres backends wait on (every 2 s) and container CPU/memory (every 5 s).
start_samplers() {
  local dir="$1"
  (
    while true; do
      "${COMPOSE[@]}" exec -T postgres psql -U postgres -d ledger -AtF $'\t' -c \
        "SELECT now()::time(0), coalesce(wait_event_type,'cpu'), coalesce(wait_event,'running'),
                left(regexp_replace(query, '\s+', ' ', 'g'), 70), count(*)
           FROM pg_stat_activity
          WHERE datname = 'ledger' AND state = 'active' AND pid <> pg_backend_pid()
          GROUP BY 1, 2, 3, 4" >>"$dir/db-waits.tsv" 2>/dev/null || true
      sleep 2
    done
  ) &
  DB_SAMPLER=$!
  (
    while true; do
      docker stats --no-stream --format '{{.Name}}\t{{.CPUPerc}}\t{{.MemUsage}}' >>"$dir/docker-stats.tsv" 2>/dev/null || true
      sleep 5
    done
  ) &
  STATS_SAMPLER=$!
}

stop_samplers() {
  kill "$DB_SAMPLER" "$STATS_SAMPLER" 2>/dev/null || true
  wait "$DB_SAMPLER" "$STATS_SAMPLER" 2>/dev/null || true
}

# run_one <name> <scenario> <shards> [chain] [NAME=value ...]
run_one() {
  local name="$1" scenario="$2" shards="$3" chain="$4"
  shift 4
  wanted "$name" || return 0
  local run_id="$SUITE-$name" dir="load-tests/out/$SUITE-$name"
  mkdir -p "$dir"
  log "run $name: $scenario, shards=$shards, offered ${RATE}/s (burst ${BURST_RATE}/s) for ${DURATION}s"
  start_samplers "$dir"
  local start end
  start=$(date +%s)
  # k6 exits 99 when a threshold (the target SLOs) is crossed: recorded, not fatal.
  k6_run "$run_id" "$scenario" "$shards" "$@" 2>&1 | tee "$dir/k6.log" | grep -v '^ Container' || true
  end=$(date +%s)
  stop_samplers

  local window=$((end - start))
  local unlimited
  # Single tenant: the check covers the whole database, so exempt the funding balance of every run
  # still in it (this suite's earlier runs and warmups, earlier suites), not only this run's.
  # Ids from runs against an older database are not found and change nothing.
  unlimited=$(python3 -c 'import glob,json
ids=set()
for f in glob.glob("load-tests/out/*/result.json"):
    try: ids.update(json.load(open(f)).get("unlimited_balances", []))
    except (OSError, ValueError): pass
print(",".join(sorted(ids)))')

  log "invariants of the ledger (queue drain, sum = 0, floors, recompute$([[ $chain == true ]] && echo ', hash chain'))"
  local chain_url=""
  [[ "$chain" == "true" ]] && chain_url="$API/admin/verify-chain"
  set +e
  # The chain verify is an admin call through Envoy: the checker presents the `admin` certificate
  # (PKCS#12, password changeit) and trusts the dev CA.
  env UNLIMITED_BALANCES="$unlimited" DRAIN_TIMEOUT_SECONDS=600 CHAIN_VERIFY_URL="$chain_url" \
    CLIENT_P12="$CERTS/admin.p12" CLIENT_P12_PASSWORD=changeit CA_CERT="$CERTS/ca.pem" \
    ./gradlew -q --console=plain :ledger-test-support:loadTestInvariants >"$dir/invariants.txt" 2>&1
  local status=$?
  set -e
  tail -n 4 "$dir/invariants.txt"
  echo "$status" >"$dir/invariants.exit"

  # Server-side numbers from Prometheus, read now (after the queue has drained and at least one
  # more scrape) over a window from the run's start: the queued end-to-end histogram includes
  # every queued posting of the run.
  sleep 20
  end=$(date +%s)
  window=$((end - start))
  local queued_p50 queued_p95 queued_p99 peak
  queued_p50=$(prom_query "histogram_quantile(0.50, sum by (le) (increase(ledger_queue_end_to_end_duration_seconds_bucket[${window}s])))" "$end")
  queued_p95=$(prom_query "histogram_quantile(0.95, sum by (le) (increase(ledger_queue_end_to_end_duration_seconds_bucket[${window}s])))" "$end")
  queued_p99=$(prom_query "histogram_quantile(0.99, sum by (le) (increase(ledger_queue_end_to_end_duration_seconds_bucket[${window}s])))" "$end")
  peak=$(prom_query "max_over_time(sum(rate(k6_postings_total{run=\"$run_id\"}[15s]))[${window}s:5s])" "$end")
  cat >"$dir/prom.json" <<EOF
{"window_s": $window, "start": $start, "end": $end,
 "queued_e2e_s": {"p50": $queued_p50, "p95": $queued_p95, "p99": $queued_p99},
 "peak_tps_15s": $peak}
EOF
}

# The mTLS certificates (a no-op when dev-certs/ is already complete and valid).
scripts/dev-certs.sh

mkdir -p load-tests/out
log "suite $SUITE: RATE=$RATE BURST_RATE=$BURST_RATE DURATION=${DURATION}s USERS=$USERS SHARDS=$SHARDS"

SALARY_RATE=$(( RATE / CHUNK_SIZE > 0 ? RATE / CHUNK_SIZE : 1 ))
SALARY_BURST=$(( BURST_RATE / CHUNK_SIZE > 0 ? BURST_RATE / CHUNK_SIZE : 1 ))

if [[ -z "$ONLY" || "$ONLY" != "mixed-chain" ]]; then
  start_stack false
  run_one p2p p2p 0 false
  run_one fee-sharded fee-hot "$SHARDS" false
  run_one cashin-sharded cash-in "$SHARDS" false
  # Salary: RATE counts chunks of CHUNK_SIZE employees, so offer the same postings per second.
  run_one salary-sharded salary-batch "$SHARDS" false "RATE=$SALARY_RATE" "BURST_RATE=$SALARY_BURST"
  run_one mixed mixed "$SHARDS" false
fi

if wanted mixed-chain; then
  start_stack true
  run_one mixed-chain mixed "$SHARDS" true
  # Leave the stack as it normally runs.
  export JBLINK_TRANSACTION_HASHCHAIN_ENABLED=false
  "${COMPOSE[@]}" up -d ledger >/dev/null 2>&1 || true
fi

log "building load-tests/results/$SUITE"
python3 load-tests/report.py "$SUITE"
