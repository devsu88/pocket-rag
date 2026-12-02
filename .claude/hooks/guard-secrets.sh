#!/usr/bin/env bash
set -euo pipefail

# Build-time guardrail: prevent committing secrets, signing configs, release AABs, or large .litertlm binaries.
cmd=$(jq -r '.tool_input.command // ""' < /dev/stdin 2>/dev/null || true)

if [[ "$cmd" == *"git commit"* ]] || [[ "$cmd" == *"git add"* ]]; then
  if git diff --cached --name-only 2>/dev/null | grep -qE '\.(litertlm|jks|keystore|p12|aab)$|(^|/)keystore\.properties$|(^|/)\.env(\.|$)'; then
    echo "Blocked: refusing to commit model binaries, release AABs, or secret/keystore files." >&2
    exit 2
  fi
fi

exit 0
