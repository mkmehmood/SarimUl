#!/usr/bin/env bash
# Creates the Android release signing key and prints the GitHub Actions secrets for it.
# Run this on YOUR computer (needs JDK's keytool). Nothing is uploaded anywhere.
#
#   ./scripts/generate-signing-secrets.sh            # make a new key
#   ./scripts/generate-signing-secrets.sh --existing /path/to/old.keystore   # describe a key you already have
#
# IMPORTANT: Android only installs an update over an app signed with the SAME key. If installed phones were
# built with debug.keystore (DEBUG_KEYSTORE_BASE64), keep using that key. A new key means everyone uninstalls first.
set -euo pipefail

OUT_DIR="${OUT_DIR:-$HOME/sarim-signing}"
ALIAS="${KEY_ALIAS:-sarim}"
mkdir -p "$OUT_DIR"; chmod 700 "$OUT_DIR"

rand() { { LC_ALL=C tr -dc 'A-Za-z0-9' </dev/urandom | head -c 24; } || true; }

if [ "${1:-}" = "--existing" ]; then
  KS="${2:?path to keystore}"
  read -r -s -p "Keystore password: " STORE_PW; echo
  read -r -p "Key alias: " ALIAS
  read -r -s -p "Key password (Enter if same as keystore): " KEY_PW; echo
  KEY_PW="${KEY_PW:-$STORE_PW}"
else
  KS="$OUT_DIR/sarim-release.jks"
  [ -e "$KS" ] && { echo "$KS already exists; refusing to overwrite it."; exit 1; }
  STORE_PW="$(rand)"; KEY_PW="$STORE_PW"
  keytool -genkeypair -keystore "$KS" -storetype PKCS12 -alias "$ALIAS" \
    -keyalg RSA -keysize 4096 -validity 36500 \
    -storepass "$STORE_PW" -keypass "$KEY_PW" \
    -dname "CN=Gull & Zubair Naswar Dealers, O=Sarim, C=PK"
fi

B64_FILE="$OUT_DIR/RELEASE_KEYSTORE_BASE64.txt"
base64 < "$KS" | tr -d '\n' > "$B64_FILE"; chmod 600 "$B64_FILE"
echo
echo "Certificate fingerprints (the release notes show the SHA-1):"
keytool -list -v -keystore "$KS" -alias "$ALIAS" -storepass "$STORE_PW" | grep -E "SHA1:|SHA256:"
echo
echo "GitHub -> Settings -> Secrets and variables -> Actions -> New repository secret:"
echo "  RELEASE_KEYSTORE_BASE64 = (paste the whole contents of $B64_FILE)"
echo "  RELEASE_STORE_PASSWORD  = $STORE_PW"
echo "  RELEASE_KEY_ALIAS       = $ALIAS"
echo "  RELEASE_KEY_PASSWORD    = $KEY_PW"
echo
echo "Or with the GitHub CLI (run inside the repo, after 'gh auth login'):"
echo "  gh secret set RELEASE_KEYSTORE_BASE64 < <(base64 < '$KS' | tr -d '\\n')"
echo "  gh secret set RELEASE_STORE_PASSWORD  --body '$STORE_PW'"
echo "  gh secret set RELEASE_KEY_ALIAS       --body '$ALIAS'"
echo "  gh secret set RELEASE_KEY_PASSWORD    --body '$KEY_PW'"
echo
echo "Keystore file: $KS   <- back this up somewhere safe (password manager + offline copy)."
echo "Lose it and no installed phone can ever be updated again. Never commit it."
