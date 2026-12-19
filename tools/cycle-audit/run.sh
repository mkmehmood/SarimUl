#!/bin/sh
# Headless full-cycle audit: purchase -> produce -> sell (direct + rep) -> pay, using the REAL SarimRepository
# on in-memory SQLite, checked against an independent oracle. See README.md for the one-time setup.
set -e
HERE="$(cd "$(dirname "$0")" && pwd)"; ROOT="$HERE/../.."
: "${AUDIT_HOME:=$HOME/cycle-audit-deps}"   # kotlinc/, sqlite-jdbc.jar, slf4j-api.jar, sqlite-jni/
K="$AUDIT_HOME/kotlinc"; WORK="$(mktemp -d)"
SRC="$ROOT/shared/src/commonMain/kotlin/com/example"
JVM_SRC="$ROOT/shared/src/jvmCommonMain/kotlin/com/example"
cp -r "$SRC" "$WORK/src"
cp -r "$JVM_SRC/platform" "$WORK/src/platform_jvm"
rm -f "$WORK/src/data/local/SarimDatabase.kt"
CP="$K/lib/kotlinx-coroutines-core-jvm.jar:$K/lib/kotlin-reflect.jar:$AUDIT_HOME/sqlite-jdbc.jar:$AUDIT_HOME/slf4j-api.jar"
FILES=$(ls "$WORK"/src/platform/*.kt "$WORK"/src/platform_jvm/*.kt "$WORK"/src/data/local/*.kt "$WORK"/src/data/model/*.kt "$WORK"/src/data/remote/*.kt "$WORK"/src/data/repository/*.kt "$WORK"/src/util/*.kt "$WORK"/src/data/backup/SarimYearCloseMerge.kt "$WORK"/src/viewmodel/SarimMetricsEngine.kt)
"$K/bin/kotlinc" -J-Xmx4g -nowarn -jvm-target 17 -cp "$CP" "$HERE"/*.kt $FILES -d "$WORK/out" 2>&1 | grep -v "^warning\|JAVA_TOOL" || true
java -Djava.library.path="$AUDIT_HOME/sqlite-jni" -cp "$CP:$WORK/out:$K/lib/kotlin-stdlib.jar" com.example.audit.FuzzKt "${1:-150}" 2>&1 | grep -v "JAVA_TOOL\|SLF4J"
