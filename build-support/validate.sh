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
        ui=SKIP
        if [[ $1 == changed ]]; then
            selection=$(python3 build-support/validation_selection.py --local-gate)
            mode=${selection%%$'\n'*}
            read -r ui checkout <<< "${selection#*$'\n'}"
        else
            mode=$(python3 build-support/validation_selection.py --gate "${refs[@]}")
        fi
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
            case "$ui" in
                DEFER) exit 3 ;;
                RUN)
                    if [[ -z ${PREFLIGHT_MANIFEST:-} ]]; then
                        echo "Required android-ui: set PREFLIGHT_MANIFEST to a freshly prepared fixture." >&2
                        exit 2
                    fi
                    python3 build-support/preflight.py local-ui --manifest "$PREFLIGHT_MANIFEST" --source-commit "$checkout"
                    ;;
                SKIP) ;;
                *) echo "Invalid local android-ui selection." >&2; exit 2 ;;
            esac
        fi
        ;;
    prototype)
        selection=$(python3 build-support/validation_selection.py --prototype-gate)
        if [[ -z $selection ]]; then
            echo "Prototype pilot: using the required changed gate."
            exec bash build-support/validate.sh changed
        fi
        echo "Prototype pilot: eligible. Run the required gate separately."
        if [[ ! -x ${CHROMIUM_EXECUTABLE:-} || ! -d ${PLAYWRIGHT_MODULE:-} ]]; then
            echo "Set CHROMIUM_EXECUTABLE and PLAYWRIGHT_MODULE to installed browser tools." >&2
            exit 2
        fi
        read -r digest prototype <<< "$selection"
        unshare --map-current-user --net -- node build-support/check-prototype-a.cjs "$prototype" "$digest"
        ;;
    plan) shift; python3 build-support/validation_selection.py "$@" ;;
    *) echo "Usage: $0 [all|python|android|plan|prototype|changed|ci|ci-android]" >&2; exit 2 ;;
esac
