#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."

python_checks() {
    python3 -m unittest discover -s tests/research
    python3 -m unittest discover -s tests/build_version
}

validate_mode() {
    local group='(product|motion-hu|sdr-hu|sdr-bench)'
    if [[ $1 != full && $1 != docs && ! $1 =~ ^$group(\ $group)*$ ]]; then
        echo "Invalid validation mode" >&2
        exit 2
    fi
}

android_checks() {
    local mode=${1-full} group module product=false
    local -a groups tasks=()
    validate_mode "$mode"
    read -ra groups <<< "$mode"
    for group in "${groups[@]}"; do
        case "$group" in
            full)
                product=true
                tasks=(test lint assembleDebug assemblePreflight) ;;
            product)
                product=true
                tasks+=(:ui-contract:test :app:assemblePreflight)
                for module in app ui-compose ui-sandbox; do
                    tasks+=(":${module}:test" ":${module}:lint" ":${module}:assembleDebug")
                done ;;
            motion-hu|sdr-hu|sdr-bench)
                tasks+=(":${group}:testDebugUnitTest" ":${group}:lintDebug" ":${group}:assembleDebug") ;;
            *) echo "Invalid Android group" >&2; exit 2 ;;
        esac
    done
    if [[ $product == true ]]; then
        ./gradlew -p build-support/ui-contract-consumer check
        ./gradlew -p build-support/ui-compose-standalone :ui-compose:assembleDebug :ui-sandbox:checkSandboxIsolation
    fi
    ./gradlew "${tasks[@]}"
    if [[ $product == true ]]; then
        sha256sum app/build/outputs/apk/debug/app-debug.apk app/build/outputs/apk/preflight/app-preflight.apk
    fi
}

case "${1:-all}" in
    all) python_checks; android_checks ;;
    python) python_checks ;;
    android) android_checks ;;
    ci-android) android_checks "$ANDROID_GATE" ;;
    changed|ci)
        refs=()
        if [[ $1 == ci ]]; then
            refs=("$GITHUB_EVENT_NAME" "$PLAN_BASE" "$PLAN_HEAD")
        fi
        mode=$(python3 build-support/validation_selection.py --gate "${refs[@]}")
        validate_mode "$mode"
        if [[ $mode == docs ]]; then
            echo "Gate: docs. Skipping Python and Android suites."
        else
            echo "Gate: Python and Android ($mode)."
        fi
        if [[ $1 == ci ]]; then
            echo "mode=$mode" >> "$GITHUB_OUTPUT"
        elif [[ $mode != docs ]]; then
            python_checks
            android_checks "$mode"
        fi
        ;;
    plan) shift; python3 build-support/validation_selection.py "$@" ;;
    *) echo "Usage: $0 [all|python|android|plan|changed|ci|ci-android]" >&2; exit 2 ;;
esac
