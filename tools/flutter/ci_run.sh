#!/usr/bin/env bash
# Run a command; on failure publish the tail of its output as a GitHub Actions error annotation so the reason is
# readable through the API/UI summary without downloading logs.   usage: ci_run.sh <title> <command...>
title="$1"; shift
out="$(mktemp)"
"$@" 2>&1 | tee "$out"
code=${PIPESTATUS[0]}
if [ "$code" -ne 0 ]; then
  msg="$(tail -n 40 "$out" | sed 's/%/%25/g' | awk 'BEGIN{ORS="%0A"} {print}' | cut -c1-3500)"
  echo "::error title=${title} failed (exit ${code})::${msg}"
fi
exit "$code"
