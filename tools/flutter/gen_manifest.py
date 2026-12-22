#!/usr/bin/env python3
"""Generate docs/flutter/work-packages.json from the Kotlin source tree.

The manifest is the single source of truth for the Flutter rewrite: every Kotlin/Swift source file and every
test file is assigned to exactly one work package (WP). Re-run after the Kotlin tree changes:

    python3 tools/flutter/gen_manifest.py            # rewrite the manifest (keeps each WP's status/notes)
    python3 tools/flutter/gen_manifest.py --check    # fail if any file is unassigned or the manifest is stale

Statuses written by agents (todo | in_progress | blocked | done) are preserved across regeneration.
"""
import fnmatch, json, os, re, sys, collections

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
OUT = os.path.join(ROOT, "docs", "flutter", "work-packages.json")
C = "shared/src/commonMain/kotlin/com/example/"
CHUNK_LINES = 700      # max lines an agent should hold in context for one chunk
BUCKET_LINES = 1500    # max lines per WP when grouping many small files
BIG_FILE = 1200        # files above this get function-boundary chunks

PHASES = [
  {"id": "P0", "name": "Spike and decision", "gate": "G0", "requires_gates": []},
  {"id": "P1", "name": "Primitives, models, crypto", "gate": "G1", "requires_gates": ["G0"]},
  {"id": "P2", "name": "Database and backup", "gate": "G2", "requires_gates": ["G1"]},
  {"id": "P3", "name": "Pure engines", "gate": "G3", "requires_gates": ["G1"]},
  {"id": "P4", "name": "Cloud schema, sync, repositories", "gate": "G4", "requires_gates": ["G2", "G3"]},
  {"id": "P5", "name": "App state", "gate": "G5", "requires_gates": ["G4"]},
  {"id": "P6", "name": "Documents and rendering", "gate": "G6", "requires_gates": ["G3"]},
  {"id": "P7", "name": "UI foundation", "gate": "G7", "requires_gates": ["G3"]},
  {"id": "P8", "name": "Tabs and screens", "gate": "G8", "requires_gates": ["G5", "G6", "G7"]},
  {"id": "P9", "name": "Native bridges, packaging, cutover", "gate": "G9", "requires_gates": ["G4"]},
]

# Gate criteria are machine-visible so an orchestrator can refuse to advance. "human" = a person must sign off.
GATES = {
  "G0": {"criteria": ["parity runner passes end to end on one suite", ".gznd legacy fixture decrypts in Dart",
                      "drift opens a real Room v11 file", "link-engine slice matches fixtures",
                      "Overview tab golden within 2% on the seeded dataset",
                      "Android Firebase SDK vs REST behaviour differences documented (listeners, offline cache, auth flows)",
                      "agent throughput measured (lines ported per session, first-pass parity rate)"], "human": True},
  "G1": {"criteria": ["Kotlin CI green at the commit fixtures were generated from", "all P1 fixtures and ported tests pass",
                      "roundHalfUp edge fixtures pass", "dart test packages/sarim_core green", "no STUB( owned by P1 remains"], "human": False},
  "G2": {"criteria": ["Room v11 sample db opens in drift both ways", "migration tests ported", "backup round-trips with the Kotlin app both ways",
                      "in-place vs clean install decision recorded"], "human": True},
  "G3": {"criteria": ["all engine fixtures and ported tests pass", "local reconciler runs the 7 steps in the documented order",
                      "no STUB( owned by P3 remains"], "human": False},
  "G4": {"criteria": ["all wire fixtures pass including legacy split transfers", "repository and sync scenarios pass",
                      "emulator convergence test passes against the Kotlin client", "no STUB( owned by P4 remains"], "human": True},
  "G5": {"criteria": ["state layer tests pass", "headless boot on the seeded dataset yields the Kotlin metrics snapshot"], "human": False},
  "G6": {"criteria": ["draw-command fixtures exact", "invoice and statement PDF goldens within tolerance including Urdu"], "human": True},
  "G7": {"criteria": ["routes equal SarimRoutes constants", "component goldens reviewed", "deep-link tests pass"], "human": False},
  "G8": {"criteria": ["every tab and screen work package done", "goldens within 2% or human-approved", "human visual sign-off on all screens"], "human": True},
  "G9": {"criteria": ["no STUB( left", "platform checklist per OS signed off", "in-place upgrade test from the last KMP release passes",
                      "shadow run over a full accounting period shows no data diff", "owner sign-off"], "human": True},
}

# disposition: PORT (rewrite in Dart) | NATIVE_KEEP (stays Kotlin, bridged by MethodChannel)
#              REPLACED (a Flutter plugin or the Dart runtime replaces it) | DROP (not needed in Flutter)
# Each spec: (id, phase, title, dart_pkg, dart_dir, disposition, [globs relative to repo root], bucket_cap or None)
SPECS = [
  # ---- P0 ----
  ("WP-000", "P0", "Bootstrap Flutter workspace, CI, parity runner skeleton", "workspace", "", "PORT", [], None),
  ("WP-001", "P0", "Kotlin parity exporter (golden fixtures) - see docs/flutter/PARITY.md", "workspace", "parity", "PORT", [], None),
  ("WP-002", "P0", "Vertical-slice spike (formatting + link engine slice + .gznd + real Room v11 file + Overview tab)", "workspace", "spike", "PORT", [], None),
  # ---- P1 ----
  ("WP-101", "P1", "Platform primitives (clock, crypto, time, JSON, URL, number format, lock, http)", "sarim_core", "lib/platform", "PORT", [C+"platform/*.kt"], None),
  ("WP-102", "P1", "Models, 25 entity classes (plain Dart, no drift), JSON codecs, route constants, lock-secret codec", "sarim_core", "lib/models", "PORT", [C+"data/model/*.kt", C+"security/*.kt", C+"SharedPlatform.kt", C+"ui/navigation/SarimRoutes.kt", C+"data/local/SarimEntities.kt", C+"data/local/JsonCodecs.kt", C+"data/local/AppPrefsRules.kt"], None),
  ("WP-103", "P1", "Pure utilities (phone, geo, order, sanitizers, display names, formats, colors tokens)", "sarim_core", "lib/util", "PORT", [
      C+"util/PhoneFormat.kt", C+"util/PhoneNumbers.kt", C+"util/GeoDistance.kt", C+"util/CostIndex.kt", C+"util/DefaultStore.kt",
      C+"util/TxOrder.kt", C+"util/SecuritySanitizers.kt", C+"util/DialogMessageParser.kt", C+"util/DialogModels.kt",
      C+"util/SarimDisplayNames.kt", C+"util/SarimFormat.kt", C+"util/SarimLocalTxNotes.kt", C+"util/PasswordResetLinks.kt",
      C+"util/SplashQuotes.kt", C+"util/ShareOutcome.kt", C+"util/SarimFeedback.kt", C+"util/AppLockGuard.kt", C+"util/PhotoResolver.kt"], None),
  # ---- P2 ----
  ("WP-201", "P2", "Drift tables + DAO queries + migrations for schema v11 parity with Room (entities live in WP-102)", "sarim_data", "lib/db", "PORT", [C+"data/local/*.kt"], None),
  ("WP-202", "P2", "Backup service, .gznd v4 crypto, restore logic, year-close merge", "sarim_data", "lib/backup", "PORT", [C+"data/backup/*.kt"], None),
  # ---- P3 ----
  ("WP-301", "P3", "Link engine (balances, ledger projections, partyBalance, cash in hand)", "sarim_core", "lib/engines", "PORT", [C+"data/repository/SarimLinkEngine.kt"], None),
  ("WP-302", "P3", "Formula, pool, units, seed helpers", "sarim_core", "lib/engines", "PORT", [
      C+"data/repository/SarimFormulaEngine.kt", C+"data/repository/SarimFormulaPool.kt", C+"data/repository/FormulaUnitsReconciler.kt",
      C+"data/repository/SarimSeedAndFormulaHelper.kt", C+"data/repository/SarimMixCalcRecords.kt", C+"data/repository/OperatingCategoriesHelper.kt"], None),
  ("WP-303", "P3", "Zakat engine, detail, periods", "sarim_core", "lib/engines", "PORT", [C+"data/repository/SarimZakat*.kt"], None),
  ("WP-304", "P3", "Summaries and stock checks (payments, store, factory, stock)", "sarim_core", "lib/engines", "PORT", [
      C+"data/repository/SarimPaymentsSummary.kt", C+"data/repository/SarimStoreSummary.kt", C+"data/repository/SarimFactorySummary.kt",
      C+"data/repository/SarimStockCheck.kt"], None),
  ("WP-305", "P3", "Recycle bin engines, patch overlay, failed-ops queue", "sarim_core", "lib/engines", "PORT", [
      C+"data/repository/RecycleBin*.kt", C+"data/repository/SarimRecycleRestoreEngine.kt", C+"data/repository/SarimPatchOverlay.kt",
      C+"data/repository/FailedOpsQueue.kt"], None),
  ("WP-306", "P3", "Local reconciler (the fixed 7-step order)", "sarim_core", "lib/engines", "PORT", [C+"data/repository/SarimLocalReconciler.kt"], None),
  ("WP-307", "P3", "AI engines (audit, buyer insights, business insights)", "sarim_core", "lib/insights", "PORT", [C+"data/ai/*.kt"], None),
  ("WP-308", "P3", "Metrics engine", "sarim_core", "lib/engines", "PORT", [C+"viewmodel/SarimMetricsEngine.kt"], None),
  ("WP-309", "P3", "Caller lookup, action-notifier logic, statement data models", "sarim_core", "lib/util", "PORT", [
      C+"util/CallerLookup.kt", C+"util/SarimActionNotifierLogic.kt", C+"util/StatementData.kt", C+"util/StatementKind.kt"], None),
  # ---- P4 ----
  ("WP-401", "P4", "Firestore schema, value codec, pull mappers, uuid registry", "sarim_data", "lib/remote", "PORT", [
      C+"data/remote/SarimFirestoreSchema.kt", C+"data/remote/SarimFirestoreValueCodec.kt", C+"data/remote/SarimFirestorePullMappers.kt",
      C+"data/remote/UuidSyncRegistry.kt", C+"data/remote/NotificationTarget*.kt", C+"data/remote/RemoteActivityPlanner.kt"], None),
  ("WP-402", "P4", "REST client, auth, cloud backend, sync remote, rate limiter, push notifier, IP location", "sarim_data", "lib/remote", "PORT", [
      C+"data/remote/SarimFirestoreRestClient.kt", C+"data/remote/CloudBackend.kt", C+"data/remote/SyncRemote.kt",
      C+"data/remote/LoginRateLimiter.kt", C+"data/remote/SarimPushNotifier.kt", C+"data/remote/SarimIpLocationProvider.kt"], None),
  ("WP-403", "P4", "SarimRepository (local writes, saves, edits, deletes)", "sarim_data", "lib/repository", "PORT", [C+"data/repository/SarimRepository.kt"], None),
  ("WP-404", "P4", "SarimSyncAndBackupRepository (pull/push, outbox, recycle bin, tombstones)", "sarim_data", "lib/repository", "PORT", [C+"data/repository/SarimSyncAndBackupRepository.kt"], None),
  # ---- P5 ----
  ("WP-501", "P5", "Riverpod state: SarimViewModel split by domain slice", "apps/sarim", "lib/state", "PORT", [C+"viewmodel/SarimViewModel.kt"], None),
  ("WP-502", "P5", "Base view models, close-year state, platform seam", "apps/sarim", "lib/state", "PORT", [C+"viewmodel/Base*.kt", C+"viewmodel/SarimCloseYearState.kt", C+"viewmodel/SarimPlatform.kt"], None),
  # ---- P6 ----
  ("WP-601", "P6", "Document draw commands, invoice and statement layouts, reports, customer list PDF", "sarim_pdf", "lib", "PORT", [
      C+"util/DocumentDrawCommands.kt", C+"util/InvoiceDrawLayoutBuilder.kt", C+"util/InvoiceLayoutSpec.kt", C+"util/StatementLayout.kt",
      C+"util/StatementPdfLayout.kt", C+"util/StatementTextBuilder.kt", C+"util/ReportModels.kt", C+"util/ReportSpecs.kt", C+"util/CustomerListPdf.kt",
      C+"util/ProductionPhotoShareHook.kt"], None),
  # ---- P7 ----
  ("WP-701", "P7", "Theme tokens, colors, fonts", "sarim_ui", "lib/theme", "PORT", [C+"ui/theme/*.kt", C+"util/SarimColors.kt"], None),
  ("WP-702", "P7", "Navigation (routes, nav memory, deep links)", "apps/sarim", "lib/navigation", "PORT", [C+"ui/navigation/*.kt"], None),
  ("WP-703", "P7", "Shared UI components", "sarim_ui", "lib/components", "PORT", [C+"ui/components/*.kt"], BUCKET_LINES),
  ("WP-704", "P7", "App shell (splash, auth, shell, drawer)", "apps/sarim", "lib/shell", "PORT", [C+"ui/shell/*.kt"], None),
  # ---- P8 ---- one WP per tab / screen file, added programmatically below
  # ---- P9 ----
  ("WP-901", "P9", "Android native services kept in Kotlin (call overlay/screening, installer, integrity)", "android_native", "", "NATIVE_KEEP", [
      "app/src/main/java/com/example/util/Call*.kt", "app/src/main/java/com/example/util/IncomingCallReceiver.kt",
      "app/src/main/java/com/example/util/AndroidUpdatePlatform.kt", "app/src/main/java/com/example/security/AndroidIntegrityGuard.kt",
      "app/src/main/java/com/example/ui/components/CallSummarySetupDialog.kt"], None),
  ("WP-902", "P9", "Android host features replaced by Flutter plugins (FCM, workers, camera, share, location, files)", "apps/sarim", "lib/platform", "REPLACED", [
      "app/src/main/java/com/example/MainActivity.kt", "app/src/main/java/com/example/data/**/*.kt", "app/src/main/java/com/example/work/*.kt",
      "app/src/main/java/com/example/ui/**/*.kt", "app/src/main/java/com/example/viewmodel/*.kt", "app/src/main/java/com/example/util/*.kt"], None),
  ("WP-903", "P9", "Desktop shell: window, tray, file dialogs, PDF/PNG, chimes", "apps/sarim", "lib/platform/desktop", "REPLACED", ["desktopApp/src/main/**/*.kt", "shared/src/desktopMain/**/*.kt"], None),
  ("WP-904", "P9", "iOS actuals and SwiftUI wrapper replaced by Flutter runner and plugins", "apps/sarim", "ios", "REPLACED", ["shared/src/iosMain/**/*.kt", "iosApp/**/*.swift"], None),
  ("WP-905", "P9", "JVM shared actuals and Android bridge replaced by Dart runtime and plugins", "apps/sarim", "lib/platform", "REPLACED", ["shared/src/jvmCommonMain/**/*.kt", "shared/src/androidMain/**/*.kt"], None),
  ("WP-906", "P9", "Release pipeline, signing, in-place upgrade test, staged rollout", "workspace", ".github", "PORT", [], None),
]

def read(p):
    with open(os.path.join(ROOT, p), encoding="utf8", errors="replace") as f:
        return f.read()

def all_files(globs_roots, exts):
    out = []
    for r in globs_roots:
        base = os.path.join(ROOT, r)
        for d, _, fs in os.walk(base):
            for f in fs:
                if f.endswith(exts):
                    out.append(os.path.relpath(os.path.join(d, f), ROOT).replace(os.sep, "/"))
    return sorted(out)

def snake(name):
    s = re.sub(r"(.)([A-Z][a-z]+)", r"\1_\2", name)
    s = re.sub(r"([a-z0-9])([A-Z])", r"\1_\2", s)
    return s.lower()

def count(p):
    return read(p).count("\n") + 1

def fun_starts(text):
    pat = re.compile(r"^  (?:@\w+(?:\([^)]*\))?\s+)*(?:(?:private|internal|public|override|inline|suspend|operator)\s+)*fun\s+([\w<>.]+)", re.M)
    return [(text.count("\n", 0, m.start()) + 1, m.group(1)) for m in pat.finditer(text)]

def chunks_for(path, total):
    text = read(path)
    starts = fun_starts(text)
    if not starts:
        return [{"file": path, "start": 1, "end": total, "label": "whole file"}]
    cuts = [1]
    last = 1
    for ln, _ in starts:
        if ln - last >= CHUNK_LINES:
            cuts.append(ln)
            last = ln
    cuts.append(total + 1)
    out = []
    for a, b in zip(cuts, cuts[1:]):
        names = [n for ln, n in starts if a <= ln < b]
        label = (names[0] + " .. " + names[-1]) if names else "declarations"
        out.append({"file": path, "start": a, "end": b - 1, "label": label})
    return out

def main():
    check = "--check" in sys.argv
    src_roots = ["shared/src", "app/src/main", "desktopApp/src/main", "iosApp"]
    main_files = [p for p in all_files(src_roots, (".kt", ".swift"))
                  if "/commonTest/" not in p and "/desktopTest/" not in p and "/contractTest/" not in p]
    test_files = [p for p in all_files(["shared/src/commonTest", "shared/src/desktopTest", "shared/src/contractTest", "app/src/test", "app/src/androidTest"], (".kt",))]

    specs = list(SPECS)
    # P8: one WP per tab and per screen file
    n = 801
    for p in sorted(f for f in main_files if f.startswith(C + "ui/tabs/")):
        nm = os.path.basename(p)[:-3]
        specs.append((f"WP-{n}", "P8", f"Tab: {nm}", "apps/sarim", "lib/ui/tabs", "PORT", [p], None)); n += 1
    for p in sorted(f for f in main_files if f.startswith(C + "ui/screens/")):
        nm = os.path.basename(p)[:-3]
        specs.append((f"WP-{n}", "P8", f"Screen file: {nm}", "apps/sarim", "lib/ui/screens", "PORT", [p], None)); n += 1

    assigned = {}
    wps = []
    for (wid, phase, title, pkg, ddir, disp, globs, cap) in specs:
        files = []
        for g in globs:
            files += [f for f in main_files if fnmatch.fnmatch(f, g) and f not in assigned]
        files = sorted(set(files))
        for f in files:
            assigned[f] = wid
        wps.append({"id": wid, "phase": phase, "title": title, "disposition": disp, "dart_package": pkg, "dart_dir": ddir,
                    "_files": files, "_cap": cap})

    unassigned = [f for f in main_files if f not in assigned]
    if unassigned:
        print("UNASSIGNED source files:\n  " + "\n  ".join(unassigned)); sys.exit(1)

    # bucket big groups (components) into sub-WPs
    final = []
    for w in wps:
        if w["_cap"] and len(w["_files"]) > 1:
            buckets, cur, cur_n = [], [], 0
            for f in w["_files"]:
                c = count(f)
                if cur and cur_n + c > w["_cap"]:
                    buckets.append(cur); cur, cur_n = [], 0
                cur.append(f); cur_n += c
            if cur: buckets.append(cur)
            for i, b in enumerate(buckets, 1):
                nw = dict(w); nw["id"] = f"{w['id']}.{i}"; nw["title"] = f"{w['title']} (part {i}/{len(buckets)})"; nw["_files"] = b
                final.append(nw)
        else:
            final.append(w)
    wps = final
    file_wp = {}
    for w in wps:
        for f in w["_files"]:
            file_wp[f] = w["id"]

    # declared symbols per WP: type names, plus long top-level function names that are unique across the tree.
    # Symbols declared in REPLACED / NATIVE_KEEP packages are ignored for dependency edges (platform duplicates).
    disp_of = {w["id"]: w["disposition"] for w in wps}
    decl, fun_owner = {}, {}
    for f, wid in file_wp.items():
        if not f.endswith(".kt") or disp_of[wid] != "PORT": continue
        t = read(f)
        for m in re.finditer(r"\b(?:class|object|interface|typealias)\s+([A-Z]\w+)", t):
            decl.setdefault(m.group(1), wid)
        for m in re.finditer(r"^(?:internal |private |public )?(?:suspend )?fun\s+(?:[\w<>.]+\.)?([a-zA-Z]\w{9,})\(", t, re.M):
            fun_owner.setdefault(m.group(1), set()).add(wid)
    for name, owners in fun_owner.items():
        if len(owners) == 1 and name not in decl:
            decl[name] = next(iter(owners))
    ident = re.compile(r"\b[A-Za-z_]\w{3,}\b")
    phase_of = {w["id"]: w["phase"] for w in wps}
    order = {p["id"]: i for i, p in enumerate(PHASES)}

    out_wps = []
    for w in wps:
        sources, deps, fwd = [], set(), set()
        for f in w["_files"]:
            sources.append({"path": f, "lines": count(f)})
            if f.endswith(".kt"):
                for tok in set(ident.findall(read(f))):
                    o = decl.get(tok)
                    if o and o != w["id"]:
                        (deps if order[phase_of[o]] <= order[w["phase"]] else fwd).add(o)
        total = sum(s["lines"] for s in sources)
        chunks = []
        for s in sources:
            if s["lines"] > BIG_FILE and s["path"].endswith(".kt"):
                chunks += chunks_for(s["path"], s["lines"])
        targets = []
        if w["disposition"] in ("PORT",) and w["dart_dir"] != "":
            pkgdir = {"workspace": "", "apps/sarim": "apps/sarim/", "android_native": "android_native/"}.get(w["dart_package"], "packages/" + w["dart_package"] + "/")
            for s in sources:
                if s["path"].endswith(".kt"):
                    targets.append(pkgdir + w["dart_dir"] + "/" + snake(os.path.basename(s["path"])[:-3]) + ".dart")
        out_wps.append({
            "id": w["id"], "phase": w["phase"], "title": w["title"], "disposition": w["disposition"],
            "dart_package": w["dart_package"], "dart_targets": targets,
            "kotlin_sources": sources, "total_lines": total,
            "chunks": chunks,
            "depends_on": sorted(deps), "forward_refs": sorted(fwd),
            "ports_tests": [], "status": "todo", "notes": "",
        })

    # tests: a test is runnable only once every layer it touches exists, so it is owned by the WP in the LATEST phase
    # among the WPs it uses substantially (>= 2 identifier hits; ties -> most hits). It then gates that WP.
    wp_by_id = {w["id"]: w for w in out_wps}
    unmapped = []
    for tf in test_files:
        t = read(tf)
        hits = collections.Counter()
        for tok in ident.findall(t):
            o = decl.get(tok)
            if o: hits[o] += 1
        strong = {k: v for k, v in hits.items() if v >= 2} or dict(hits)
        if not strong:
            unmapped.append(tf); continue
        best = sorted(strong.items(), key=lambda kv: (-order[phase_of[kv[0]]], -kv[1], kv[0]))[0][0]
        wp_by_id[best]["ports_tests"].append(tf)

    # many tests exist twice (app/src/test and shared/commonTest). Port ONE copy: prefer shared/commonTest, then desktopTest.
    prefer = {"shared/src/commonTest": 0, "shared/src/contractTest": 1, "shared/src/desktopTest": 2, "app/src/test": 3, "app/src/androidTest": 4}
    def rank(path):
        return next(v for k, v in prefer.items() if path.startswith(k))
    seen = {}
    for w in out_wps:
        for t in w["ports_tests"]:
            seen.setdefault(os.path.basename(t), []).append((rank(t), t, w["id"]))
    for w in out_wps:
        keep, dup = [], []
        for t in w["ports_tests"]:
            group = sorted(seen[os.path.basename(t)])
            if group[0][1] == t:
                keep.append(t)
            else:
                dup.append({"path": t, "duplicate_of": group[0][1]})
        w["ports_tests"] = keep
        w["duplicate_tests_do_not_port"] = dup
    edges = {w["id"]: set(w["depends_on"]) | set(w["forward_refs"]) for w in out_wps}
    for w in out_wps:
        w["co_dependent_with"] = sorted(o for o in edges[w["id"]] if w["id"] in edges.get(o, ()))
    explicit = {"WP-001": ["WP-000"], "WP-002": ["WP-000", "WP-001"], "WP-906": ["WP-000"]}
    for w in out_wps:
        if w["id"] in explicit:
            w["depends_on"] = sorted(set(w["depends_on"]) | set(explicit[w["id"]]))
    out_wps.sort(key=lambda w: (order[w["phase"]], [int(x) if x.isdigit() else 0 for x in re.split(r"[-.]", w["id"])[1:]]))
    # preserve statuses
    if os.path.exists(OUT):
        old = {w["id"]: w for w in json.load(open(OUT)).get("work_packages", [])}
        for w in out_wps:
            if w["id"] in old:
                w["status"] = old[w["id"]].get("status", "todo"); w["notes"] = old[w["id"]].get("notes", "")

    GATES_OUT = {g: dict(v, passed=False, evidence="") for g, v in GATES.items()}
    if os.path.exists(OUT):
        oldg = json.load(open(OUT)).get("gates", {})
        for g in GATES_OUT:
            if g in oldg:
                GATES_OUT[g]["passed"] = oldg[g].get("passed", False); GATES_OUT[g]["evidence"] = oldg[g].get("evidence", "")
    manifest = {
        "meta": {
            "generator": "tools/flutter/gen_manifest.py",
            "kotlin_source_files": len(main_files), "kotlin_test_files": len(test_files),
            "kotlin_test_files_unique": sum(len(w["ports_tests"]) for w in out_wps) + len(unmapped),
            "kotlin_source_lines": sum(w["total_lines"] for w in out_wps),
            "chunk_lines": CHUNK_LINES,
            "statuses": ["todo", "in_progress", "blocked", "done"],
            "dispositions": {"PORT": "rewrite in Dart", "NATIVE_KEEP": "stays Kotlin, bridged by MethodChannel",
                             "REPLACED": "a Flutter plugin or the Dart runtime replaces it; port only the behaviour, not the file",
                             "DROP": "not needed"},
        },
        "phases": PHASES,
        "gates": GATES_OUT,
        "unmapped_tests": {"note": "Android/JVM scaffolding tests that touch no portable code. Do not port.", "files": unmapped},
        "work_packages": out_wps,
    }
    text = json.dumps(manifest, indent=1, sort_keys=False) + "\n"
    if check:
        cur = open(OUT).read() if os.path.exists(OUT) else ""
        if cur != text:
            print("docs/flutter/work-packages.json is stale: run python3 tools/flutter/gen_manifest.py"); sys.exit(1)
        print("manifest ok:", len(out_wps), "work packages,", len(main_files), "source files,", len(test_files), "test files, 100% assigned")
        return
    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    open(OUT, "w").write(text)
    by_phase = collections.Counter(w["phase"] for w in out_wps)
    print("wrote", OUT)
    print("work packages:", len(out_wps), dict(sorted(by_phase.items())))
    print("source files:", len(main_files), " test files:", len(test_files), " all assigned")
    print("big-file chunks:", sum(len(w["chunks"]) for w in out_wps))
    print("forward refs (need stubs):", sum(1 for w in out_wps if w["forward_refs"]))

if __name__ == "__main__":
    main()
