# QUESTIONS.md

Two sections: decisions only the owner can make, and a log agents append to when blocked.
An agent that needs an answer sets its work package to `blocked`, adds an entry below, and stops that package.

## Owner decisions (open)

| # | Question | Why it matters | Needed by |
|---|---|---|---|
| Q1 | What is driving the move to Flutter (team skills, hiring, UI speed, a required package)? | Decides migrate vs stay on KMP; if no strong reason, stay | G0 |
| Q2 | In-place upgrade of existing Android installs, or clean install plus Firestore / `.gznd` restore? | Drift must match Room v11 either way; in-place adds the upgrade test and keeps users' unsynced data | G2 |
| Q3 | Is the iOS app live with users? Which platforms must ship in the first Flutter release? | Sets scope of P9 and the shadow period | G0 |
| Q4 | Must the Android call overlay and screening ship in the first release? | They stay Kotlin (WP-901) and need a MethodChannel bridge | G0 |
| Q5 | Does feature work on the KMP app pause or slow after G3? | Every Kotlin behaviour change re-opens fixtures (PARITY.md section 8) | G3 |
| Q6 | Who reviews at the human gates (G0, G2, G4, G6, G8, G9), and how many hours per week? | Review capacity, not code generation, sets the pace | G0 |
| Q7 | Sync transport: confirm "REST client on every platform, SDK only for push/Google sign-in" (decision D3)? | The Android app currently uses the Firebase SDK; behaviour differences are documented in the G0 spike | G0 |
| Q9 | Which Firebase project is the Flutter app meant to use? The Kotlin app uses `calculator-fabd3` (`com.gullzubair.sarim`); the uploaded config is project `gull-and-zubair-3207d` (`com.sarim.dealersapp`) | In-place upgrade of the real app needs a `com.gullzubair.sarim` client in the target project; the debug channel uses the uploaded project only | G0 |
| Q8 | Known Kotlin quirks logged by agents (`KOTLIN-QUIRK`): fix in Kotlin and Dart together, or keep? | Bug-compatible by default | per entry |

## Blocked-work log (agents append here)

Format: `### <date> <WP-id> - <one-line question>` then: what was tried, the Kotlin file and line range, the options,
and the safest default if the owner does not answer.

(none yet)
