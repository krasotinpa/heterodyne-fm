"""Report a candidate plan. The pilot never dispatches validation commands."""
import argparse
import os
import re
from pathlib import Path
import subprocess
import xml.etree.ElementTree as ET


BENCHES = ("motion-hu", "sdr-hu", "sdr-bench")
GROUPS = ("python", "product", *BENCHES, "winusb")


def git(*args):
    return subprocess.check_output(["git", *args])


def diff(*refs):
    # Disabling rename detection keeps both the deleted and the added path.
    return git("diff", "--no-renames", "--name-only", "-z", *refs, "--")


def changes(event, refs, checkout):
    if event == "local":
        base, head = "origin/main", checkout
    else:
        base, head = refs
        if not all(re.fullmatch("[0-9a-f]{40}", ref) for ref in refs):
            raise ValueError("invalid event SHA")
    if event != "push":
        bases = git("merge-base", "--all", base, head).decode().splitlines()
        if len(bases) != 1 or git("rev-parse", "--is-shallow-repository").strip() != b"false":
            raise ValueError("ambiguous or shallow history")
        base = bases[0]
    print(f"Range {event} {base}..{head}")
    data = diff(base, head)
    if event == "local":
        data += diff("--cached") + diff() + git("ls-files", "-zo", "--exclude-standard")
    if data and not data.endswith(b"\0"):
        raise ValueError("incomplete Git output")
    return {os.fsdecode(p) for p in data.split(b"\0") if p}


def affected(path):
    if path.startswith("ui-contract/src/testFixtures/") or path == "docs/research/command-catalog.md":
        return None
    if path.startswith(("app/src/", "ui-contract/src/", "ui-compose/src/", "ui-sandbox/src/",
                        "third_party/rtl/")) or path in {
        "docs/design/v1/tokens.md", "docs/design/v1/tokens.json", "docs/architecture/ui-contract-spec.md",
    }:
        return "product"
    if path.startswith("research-tools/sdr-bench-windows/"):
        return "winusb"
    for module in BENCHES:
        if path.startswith(f"research-tools/{module}/"):
            return module
    if path.startswith("tests/build_version/") or path in {
        "docs/plans/g4-2-windows-plan.md", "research-tools/analyze_capture.py", "research-tools/analyze_session.py",
        "tests/research/test_capture_analysis.py", "tests/research/test_session_analysis.py",
    }:
        return "python"
    if path in {"README.md", "README.ru.md", "docs/test-plan.md", "docs/requirements.md",
                "docs/design/v1/components.md"} or (
        path.startswith(("docs/acceptance/", "docs/plans/", "docs/validation/")) and path.endswith(".md")
    ):
        return "docs"
    return None


def compare_tests(selected, absent):
    print("JUnit XML: plan module task tests failures errors skipped suite-seconds")
    for module in ("app", "ui-compose", "ui-sandbox", *BENCHES):
        if module in absent:
            continue
        group = module if module in BENCHES else "product"
        directory = Path("research-tools", module) if module in BENCHES else Path(module)
        label = "SELECTED" if group in selected else "EXTRA"
        tasks = ["testDebugUnitTest"]
        if module == "app":
            tasks.append("testPreflightUnitTest")
        for task in tasks:
            files = (directory / "build/test-results" / task).glob("TEST-*.xml")
            suites = [ET.parse(file).getroot().attrib for file in files]
            if not suites:
                print(label, module, task, "NO-REPORT")
                continue
            counts = [sum(int(s[key]) for s in suites) for key in ("tests", "failures", "errors", "skipped")]
            seconds = sum(float(s["time"]) for s in suites)
            print(label, module, task, *counts, f"{seconds:.3f}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("event", choices=("local", "pull_request", "push"), nargs="?", default="local")
    parser.add_argument("refs", nargs="*")
    parser.add_argument("--results", action="store_true", help="compare with existing Gradle XML in this checkout")
    args = parser.parse_args()
    if len(args.refs) != (0 if args.event == "local" else 2):
        parser.error("expected local or EVENT BASE_SHA HEAD_SHA")
    checkout = git("rev-parse", "HEAD").decode().strip()
    if args.results and args.refs and checkout != args.refs[1]:
        parents = git("show", "-s", "--format=%P", "HEAD").decode().split()
        if args.event != "pull_request" or parents != args.refs:
            parser.error("results require the requested head or its GitHub PR merge checkout")
    print("PILOT only. Checkout", checkout)
    try:
        paths = changes(args.event, args.refs, checkout)
    except (subprocess.CalledProcessError, ValueError) as error:
        print("Full fallback: cannot establish complete diff:", error)
        paths = set()
    selected = {affected(p) for p in paths}
    absent = {m for m in BENCHES if not Path(f"research-tools/{m}/build.gradle.kts").is_file()}
    full = not paths or None in selected or bool(selected & absent)
    print("Check diff, documentation and links separately. WinUSB uses its own Windows workflow.")
    planned = set()
    for group in GROUPS:
        if group in absent:
            print("SKIP", group, "module absent")
        elif full:
            planned.add(group)
            print("RUN", group, "full fallback: shared, unknown, removed module or empty diff")
        elif group in selected or (group == "python" and selected != {"docs"}):
            planned.add(group)
            print("RUN", group, "affected inputs" if group != "python" else "keep Python for code changes")
        else:
            print("SKIP", group, "documentation only" if selected == {"docs"} else "no affected inputs")
    if args.results:
        compare_tests(planned, absent)


if __name__ == "__main__":
    main()
