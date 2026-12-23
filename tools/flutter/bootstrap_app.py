#!/usr/bin/env python3
"""Create the native platform folders for apps/sarim (needs the Flutter SDK on PATH).

`flutter create` is run in a temporary directory with the wanted org/project name, then only the platform folders that
are missing from apps/sarim are copied in. Existing Dart sources and pubspec.yaml are never touched.

    python3 tools/flutter/bootstrap_app.py                       # android only (CI debug build)
    python3 tools/flutter/bootstrap_app.py --platforms android,ios,windows,macos,linux

The Android applicationId becomes <org>.<name> (default com.sarim.dealersapp, matching the committed
google-services.json). The committed debug keystore is installed to ~/.android/debug.keystore by the workflow, so
every CI build is signed with the same key and installs as an update.
"""
import argparse, os, re, shutil, subprocess, sys, tempfile

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
APP = os.path.join(ROOT, "apps", "sarim")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--platforms", default="android")
    ap.add_argument("--org", default="com.sarim")
    ap.add_argument("--name", default="dealersapp")
    ap.add_argument("--label", default="Sarim Flutter (debug)")
    a = ap.parse_args()
    if shutil.which("flutter") is None:
        sys.exit("error: the Flutter SDK is not on PATH (see docs/flutter/AGENTS.md section 1)")
    plats = [p.strip() for p in a.platforms.split(",") if p.strip()]
    with tempfile.TemporaryDirectory() as tmp:
        subprocess.run(["flutter", "create", "--no-pub", "--template=app", f"--org={a.org}", f"--project-name={a.name}",
                        f"--platforms={','.join(plats)}", os.path.join(tmp, a.name)], check=True)
        for p in plats:
            src, dst = os.path.join(tmp, a.name, p), os.path.join(APP, p)
            if os.path.isdir(dst):
                print("keep existing", os.path.relpath(dst, ROOT)); continue
            shutil.copytree(src, dst)
            print("created", os.path.relpath(dst, ROOT))
    manifest = os.path.join(APP, "android", "app", "src", "main", "AndroidManifest.xml")
    if os.path.exists(manifest):
        s = open(manifest, encoding="utf8").read()
        s2 = re.sub(r'android:label="[^"]*"', f'android:label="{a.label}"', s, count=1)
        if s2 != s:
            open(manifest, "w", encoding="utf8").write(s2)
    for name in ("build.gradle.kts", "build.gradle"):
        g = os.path.join(APP, "android", "app", name)
        if os.path.exists(g):
            txt = open(g, encoding="utf8").read()
            m = re.search(r'applicationId\s*=?\s*"([^"]+)"', txt)
            print("android applicationId:", m.group(1) if m else "<not found>")
            want = f"{a.org}.{a.name}"
            if m and m.group(1) != want:
                sys.exit(f"error: applicationId {m.group(1)} != expected {want}")


if __name__ == "__main__":
    main()
