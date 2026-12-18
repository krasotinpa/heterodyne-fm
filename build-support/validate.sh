#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."

python_checks() {
    python3 -m unittest discover -s tests/research
    python3 -m unittest discover -s tests/build_version
}

android_checks() {
    ./gradlew -p build-support/ui-contract-consumer check
    ./gradlew -p build-support/ui-compose-standalone :ui-compose:assembleDebug :ui-sandbox:checkSandboxIsolation
    ./gradlew test lint assembleDebug assemblePreflight
    sha256sum app/build/outputs/apk/debug/app-debug.apk app/build/outputs/apk/preflight/app-preflight.apk
}

case "${1:-all}" in
    all) python_checks; android_checks ;;
    python) python_checks ;;
    android) android_checks ;;
    changed|ci)
        refs=()
        if [[ $1 == ci ]]; then
            refs=("$GITHUB_EVENT_NAME" "$PLAN_BASE" "$PLAN_HEAD")
        fi
        mode=$(python3 build-support/validation_selection.py --gate "${refs[@]}")
        case "$mode" in
            docs) echo "Gate: docs. Skipping Python and Android suites." ;;
            full) echo "Gate: full. Diff is not verified documentation only." ;;
            *) echo "Invalid validation mode" >&2; exit 2 ;;
        esac
        if [[ $1 == ci ]]; then
            echo "mode=$mode" >> "$GITHUB_OUTPUT"
        elif [[ $mode == full ]]; then
            python_checks
            android_checks
        fi
        ;;
    plan) shift; python3 build-support/validation_selection.py "$@" ;;
    *) echo "Usage: $0 [all|python|android|plan|changed|ci]" >&2; exit 2 ;;
esac
