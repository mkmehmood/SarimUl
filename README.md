# Sarim (Flutter)

Flutter rewrite of the Sarim business app. The Kotlin / Compose Multiplatform app lives on the `main` branch and is the reference for behaviour; this branch contains only the Flutter work.

| Path | What it is |
| --- | --- |
| `apps/sarim` | The Flutter app |
| `packages/` | `sarim_core`, `sarim_data`, `sarim_pdf`, `sarim_ui` |
| `parity/` | Parity runner that compares Dart results with the Kotlin app's expected results |
| `tools/flutter/` | Work-package and bootstrap tooling |
| `docs/flutter/`, `docs/FLUTTER_MIGRATION.md` | Plan, work packages, parity rules, open questions |
| `.github/workflows/flutter-debug.yml` | CI and debug release build |

Paths in the docs and in `tools/flutter/gen_manifest.py` that start with `shared/` or `app/` refer to files on `main`.
