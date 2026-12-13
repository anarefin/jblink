#!/usr/bin/env bash
# Makes the laptop-only mTLS certificates the docker compose stack needs (dev-certs/, git-ignored).
#
#   scripts/dev-certs.sh            # creates them if missing or close to expiry; otherwise does nothing
#   scripts/dev-certs.sh --force    # throws them away and makes new ones
#
# Only Docker is needed on the host: openssl runs inside the alpine/openssl image.
#
# What you get in dev-certs/:
#   ca.pem / ca-key.pem             the dev certificate authority (CA) everything below is signed by.
#                                   Envoy trusts client certificates signed by it; clients trust
#                                   Envoy's server certificate because of it.
#   ledger.pem / ledger-key.pem     Envoy's server certificate: spiffe://jblink.local/ledger, with
#                                   DNS names `envoy` (inside compose) and `localhost` (the laptop).
#   <name>.pem / <name>-key.pem     a client certificate per caller, whose only identity is its
#                                   SPIFFE ID (a URI SAN). The ledger maps it to roles in
#                                   ops/ledger/callers.yml:
#                                     gateway  spiffe://jblink.local/gateway  poster, reader
#                                     admin    spiffe://jblink.local/admin    admin
#                                     recon    spiffe://jblink.local/recon    ops_recon
#                                     console  spiffe://jblink.local/console  admin, poster, reader, ops_recon
#                                     k6       spiffe://jblink.local/k6       poster, reader, admin
#   <name>.p12                      the same client certificate, key and CA in one PKCS#12 file for
#                                   importing into a browser or a Java keystore.
#                                   Password: changeit
#
# Calling the API yourself:
#   curl --cacert dev-certs/ca.pem --cert dev-certs/admin.pem --key dev-certs/admin-key.pem \
#        https://localhost:8443/health
#
# Validity is deliberately short (30 days): these keys are readable by every container that
# mounts dev-certs/ and are never protected by a passphrase, so a leaked copy should stop working
# soon. Re-running the script renews them when they have less than 7 days left.
# The private keys are written world-readable (0644) on purpose: Envoy, the console and k6 read
# them as non-root users inside their containers. Never reuse anything here outside a laptop.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OUT="$ROOT/dev-certs"
IMAGE="alpine/openssl:latest"
FORCE=false

for arg in "$@"; do
  case "$arg" in
    --force) FORCE=true ;;
    -h | --help)
      sed -n '2,40p' "$0" | sed 's/^# \{0,1\}//'
      exit 0
      ;;
    *)
      echo "unknown argument: $arg (try --help)" >&2
      exit 2
      ;;
  esac
done

if ! command -v docker >/dev/null 2>&1; then
  echo "docker is required (openssl runs in a container)" >&2
  exit 1
fi

mkdir -p "$OUT"

# Everything below runs inside the container, against /out (= dev-certs/).
read -r -d '' GENERATE <<'SCRIPT' || true
set -eu
cd /out
DAYS=30
TRUST_DOMAIN=jblink.local
CLIENTS="gateway admin recon console k6"
ALL="ca ledger $CLIENTS"

complete() {
  for n in $ALL; do
    [ -s "$n.pem" ] || return 1
    [ "$n" = ca ] || [ -s "$n-key.pem" ] || return 1
    # Renew when a certificate has less than 7 days left.
    openssl x509 -in "$n.pem" -noout -checkend 604800 >/dev/null 2>&1 || return 1
  done
  for n in $CLIENTS; do [ -s "$n.p12" ] || return 1; done
  return 0
}

if [ "$FORCE" != true ] && complete; then
  echo "dev-certs/ is complete and valid; nothing to do (use --force to regenerate)"
  exit 0
fi

rm -f ./*.pem ./*.p12 ./*.srl ./*.csr ./*.cnf

echo "creating the dev CA"
openssl ecparam -name prime256v1 -genkey -noout -out ca-key.pem
openssl req -x509 -new -key ca-key.pem -sha256 -days "$DAYS" \
  -subj "/O=Jblink dev/CN=Jblink dev CA" \
  -addext "basicConstraints=critical,CA:TRUE,pathlen:0" \
  -addext "keyUsage=critical,keyCertSign,cRLSign" \
  -addext "subjectKeyIdentifier=hash" \
  -out ca.pem

# leaf <name> <serverAuth|clientAuth> <subjectAltName>
leaf() {
  name=$1 usage=$2 san=$3
  echo "creating $name ($san)"
  openssl ecparam -name prime256v1 -genkey -noout -out "$name-key.pem"
  cat >"$name.cnf" <<EOF
[ext]
basicConstraints = critical,CA:FALSE
keyUsage = critical,digitalSignature,keyEncipherment
extendedKeyUsage = $usage
subjectAltName = $san
authorityKeyIdentifier = keyid
subjectKeyIdentifier = hash
EOF
  openssl req -new -key "$name-key.pem" -subj "/O=Jblink dev/CN=$name" -out "$name.csr"
  openssl x509 -req -in "$name.csr" -CA ca.pem -CAkey ca-key.pem -CAcreateserial \
    -sha256 -days "$DAYS" -extfile "$name.cnf" -extensions ext -out "$name.pem"
  rm -f "$name.csr" "$name.cnf"
}

leaf ledger serverAuth "URI:spiffe://$TRUST_DOMAIN/ledger,DNS:envoy,DNS:localhost,IP:127.0.0.1"
for c in $CLIENTS; do
  leaf "$c" clientAuth "URI:spiffe://$TRUST_DOMAIN/$c"
  openssl pkcs12 -export -inkey "$c-key.pem" -in "$c.pem" -certfile ca.pem \
    -name "jblink-dev-$c" -passout pass:changeit -out "$c.p12"
done
rm -f ca.srl

# World-readable on purpose: the containers read them as non-root users (see the header).
chmod 0644 ./*.pem ./*.p12
# ...except the CA key: only this script needs it, and no container is meant to read it.
chmod 0600 ca-key.pem
echo "done: certificates valid for $DAYS days"
SCRIPT

docker run --rm \
  --user "$(id -u):$(id -g)" \
  -e FORCE="$FORCE" \
  -v "$OUT:/out" \
  --entrypoint sh \
  "$IMAGE" -c "$GENERATE"

echo "dev-certs: $OUT"
