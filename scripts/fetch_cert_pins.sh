#!/usr/bin/env bash
# Prints Android Network Security Config pin-sha256 values for a host's current certificate chain.
# Run this from a normal, unproxied network (your laptop, CI) -- NOT from inside a sandboxed build
# environment that might itself intercept TLS, or you will capture the wrong certificate.
#
# Usage: ./fetch_cert_pins.sh <host> [port]
set -euo pipefail
host="${1:?Usage: $0 <host> [port]}"
port="${2:-443}"

chain="$(mktemp)"
trap 'rm -f "$chain"' EXIT
echo | openssl s_client -connect "${host}:${port}" -servername "${host}" -showcerts 2>/dev/null > "$chain"

echo "Pins for ${host}:${port}  (pin each of these in network_security_config.xml, plus the leaf's issuer"
echo "as a backup -- this script already includes one level up from the leaf):"
echo

awk '/-----BEGIN CERTIFICATE-----/{c++} c && c<=2 {print} /-----END CERTIFICATE-----/{if(c==2) exit}' "$chain" \
  | csplit -s -z -f "${TMPDIR:-/tmp}/sarim_cert_" - '/-----BEGIN CERTIFICATE-----/' '{*}' 2>/dev/null || true

i=0
csplit -s -z -f "${TMPDIR:-/tmp}/sarim_leafchain_" "$chain" '/-----BEGIN CERTIFICATE-----/' '{*}' 2>/dev/null
for f in "${TMPDIR:-/tmp}"/sarim_leafchain_*; do
  i=$((i+1))
  if [ "$i" -gt 2 ]; then rm -f "$f"; continue; fi
  label="leaf's issuer (backup pin)"
  [ "$i" -eq 1 ] && label="leaf certificate (current pin)"
  subj=$(openssl x509 -in "$f" -noout -subject 2>/dev/null || echo "unknown")
  hash=$(openssl x509 -in "$f" -pubkey -noout 2>/dev/null \
    | openssl pkey -pubin -outform der 2>/dev/null \
    | openssl dgst -sha256 -binary | openssl enc -base64)
  echo "  # ${label} -- ${subj}"
  echo "  pin-sha256=\"${hash}\""
  rm -f "$f"
done
