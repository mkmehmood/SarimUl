# Cycle audit

Runs the real `SarimRepository` / `SarimLinkEngine` / `SarimMetricsEngine` on a plain JVM against in-memory SQLite
(`FakeRoom.kt` resolves every `SarimDao` method from its `@Query`/`@Insert` annotation), drives randomized
purchase -> factory batch -> production -> direct / rep-linked / rep-customer sales -> collections (incl. expired
goods) -> supplier payments -> edits/deletes, and compares every figure with an independent oracle (`Fuzz.kt`).

    tools/cycle-audit/run.sh 150      # 150 seeded cycles; prints one line per failing check

The oracle follows standard accounting rules (the web app is archived, Android is the reference): moving-average
inventory cost, advances to suppliers, receivables = customers' balances, revenue from invoices only, no credit balances.
Lines starting `diag.` are informational only. `Scen.kt` replays the three repository scenarios used by
`SarimStandardAccountingTest` (run it with `java ... com.example.audit.ScenKt`).

## One-time setup (Ubuntu)
    mkdir -p ~/cycle-audit-deps && cd ~/cycle-audit-deps
    curl -L -o k.zip https://github.com/JetBrains/kotlin/releases/download/v2.0.21/kotlin-compiler-2.0.21.zip && unzip -q k.zip
    apt-get download libandroid-json-org-java libxerial-sqlite-jdbc-java libxerial-sqlite-jdbc-jni libslf4j-java
    for d in *.deb; do dpkg -x $d x; done
    cp x/usr/share/java/json-latest-20180130.jar json.jar
    cp x/usr/share/java/sqlite-jdbc.jar . && cp x/usr/share/java/slf4j-api.jar . && cp -r x/usr/lib/x86_64-linux-gnu/jni sqlite-jni
