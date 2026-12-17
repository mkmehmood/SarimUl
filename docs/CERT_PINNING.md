# Finishing certificate pinning for api.github.com and the push Worker

`app/src/main/res/xml/network_security_config.xml` is already real and active (wired in via
`android:networkSecurityConfig` in `AndroidManifest.xml`): it blocks cleartext traffic and, in debug
builds only, trusts user-added certs for proxy debugging. **Do not replace this file** — anything placed
in `res/xml/` is a live Android resource the app will load, so a config with placeholder pins in it would
be enforced immediately and reject every real connection.

## Adding pins

1. From your own machine or CI — **not** a sandboxed/proxied build environment, see below — run:
   ```
   ./scripts/fetch_cert_pins.sh api.github.com
   ./scripts/fetch_cert_pins.sh sarim-push.3mahmoodkhan.workers.dev
   ```
   Each prints two `pin-sha256="..."` lines: the current leaf certificate's key, and its issuer one level
   up (a backup pin that still works after the leaf is simply renewed).

2. Add a `<domain-config>` block for each host **inside** the existing `network-security-config` element,
   alongside (not replacing) `<base-config>`:
   ```xml
   <domain-config>
     <domain includeSubdomains="false">api.github.com</domain>
     <pin-set expiration="2027-06-30">
       <pin digest="SHA-256">paste current pin here</pin>
       <pin digest="SHA-256">paste backup pin here</pin>
     </pin-set>
   </domain-config>
   <domain-config>
     <domain includeSubdomains="false">sarim-push.3mahmoodkhan.workers.dev</domain>
     <pin-set expiration="2027-06-30">
       <pin digest="SHA-256">paste current pin here</pin>
       <pin digest="SHA-256">paste backup pin here</pin>
     </pin-set>
   </domain-config>
   ```
   `expiration` is a safety valve: once that date passes, Android stops enforcing these specific pins and
   falls back to normal system trust, so a forgotten refresh degrades gracefully instead of locking
   everyone out. Set it a few months out and put a reminder on your calendar to redo step 1 before then —
   GitHub and Cloudflare do rotate their certificates.

3. Build a release APK and confirm the update check and a test push notification both still work, then
   confirm pinning actually rejects a connection — e.g. through a MITM proxy (Charles/mitmproxy) with a
   locally trusted cert, expecting it to be refused in a release build.

## Why this wasn't finished for you

Pinning needs the real SHA-256 key hash a phone sees when it connects to these hosts. The hashes have to
come from outside a proxied network: the sandbox this repo change was drafted in routes all outbound
HTTPS through Anthropic's own egress proxy, which re-signs every connection — confirmed by checking what
certificate came back even for `api.github.com` and `pypi.org` from there (both were signed by "Anthropic
Egress Gateway SDS Issuing CA", not the real site). Any hash captured from inside it would not match what
a real device sees, so no pin values are included here — only the mechanism and the script to generate
real ones from a normal network.
