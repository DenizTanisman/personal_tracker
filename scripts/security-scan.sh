#!/usr/bin/env bash
#
# The section 0.4 checks, runnable locally without CI.
# Skips a tool that is not installed rather than failing, and says which.

set -uo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

status=0

echo "== semgrep =="
if command -v semgrep >/dev/null 2>&1; then
    semgrep scan --config=p/security-audit --config=p/secrets --config=.semgrep.yml \
        --error --metrics=off || status=1
else
    echo "  not installed (brew install semgrep) - skipped"
fi

echo
echo "== secret scan =="
if command -v gitleaks >/dev/null 2>&1; then
    gitleaks detect --no-banner --redact || status=1
else
    echo "  gitleaks not installed - falling back to a pattern sweep"
    # Deliberately narrow: this is a backstop, not a replacement.
    if git grep -nIE '(BEGIN [A-Z ]*PRIVATE KEY|AKIA[0-9A-Z]{16}|ghp_[A-Za-z0-9]{36}|xox[baprs]-[A-Za-z0-9-]{10,})' \
        -- ':!*.md' ':!scripts/security-scan.sh' ':!.semgrep.yml'; then
        echo "  possible secret found"
        status=1
    else
        echo "  clean"
    fi
fi

echo
echo "== committed signing material =="
if git ls-files | grep -E '\.(jks|keystore|p12|pem)$|^keystore\.properties$|^local\.properties$'; then
    echo "  signing or local material is tracked - remove it"
    status=1
else
    echo "  clean"
fi

echo
echo "== cargo audit =="
if command -v cargo-audit >/dev/null 2>&1; then
    (cd core && cargo audit) || status=1
else
    echo "  not installed (cargo install cargo-audit) - skipped"
fi

exit $status
