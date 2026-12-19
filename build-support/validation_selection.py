"""Select the same offline checks locally and in CI."""
import argparse
from hashlib import sha256
import os
import re
from pathlib import Path
import subprocess
import sys
from urllib.parse import unquote, urlsplit
import xml.etree.ElementTree as ET


BENCHES = ("motion-hu", "sdr-hu", "sdr-bench")
ANDROID = ("product", *BENCHES)
GROUPS = ("python", *ANDROID, "winusb")
PROTOTYPE_A = "docs/design/v2/efir-a.prototype.html"
PROTOTYPE_A_DIGEST = "15fb9da4dfd2c00fa07a9315422fde6e5613c6e8c0cdff9b4ec5a6d810895cef"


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
    print(f"Range {event} {base}..{head}", file=sys.stderr)
    data = diff(base, head)
    if event == "pull_request" and git("show", "-s", "--format=%P", "HEAD").decode().split() == refs:
        merged = diff(refs[0], checkout)
        if not set(merged.split(b"\0")) <= set(data.split(b"\0")):
            raise ValueError("unexpected files in merge checkout")
    if event == "local":
        data += diff("--cached") + diff() + git("ls-files", "-zo", "--exclude-standard")
    if data and not data.endswith(b"\0"):
        raise ValueError("incomplete Git output")
    return base, {os.fsdecode(p) for p in data.split(b"\0") if p}


def affected(path):
    if path.startswith("research-tools/sdr-bench-windows/") or path in {
        ".github/workflows/sdr6-winusb.yml", "docs/research/command-catalog.md",
    }:
        return "winusb"
    if path.startswith("ui-contract/src/testFixtures/") or path.endswith(
        (".mk", ".sh", ".gradle", ".gradle.kts", "/CMakeLists.txt", "/gradle.properties")
    ):
        return None
    if path.startswith(("app/src/", "ui-contract/src/", "ui-compose/src/", "ui-sandbox/src/",
                        "third_party/rtl/")) or path in {
        "docs/design/v1/tokens.md", "docs/design/v1/tokens.json", "docs/architecture/ui-contract-spec.md",
    }:
        return "product"
    for module in BENCHES:
        if path.startswith(f"research-tools/{module}/src/"):
            return module
    if path.startswith("tests/build_version/") or path in {
        "docs/plans/g4-2-windows-plan.md", "research-tools/analyze_capture.py", "research-tools/analyze_session.py",
        "tests/research/test_capture_analysis.py", "tests/research/test_session_analysis.py",
    }:
        return "python"
    if Path(path).name in {"AGENTS.md", "SKILL.md"}:
        return None
    if path in {"README.md", "README.ru.md", "docs/test-plan.md", "docs/requirements.md",
                "docs/design/v1/components.md"} or (
        path.startswith(("docs/acceptance/", "docs/plans/", "docs/validation/")) and path.endswith(".md")
    ):
        return "docs"
    return None


def android_ui_inputs(groups, diff_known):
    if not diff_known:
        return ["complete diff unavailable"]
    reasons = []
    for path, group in sorted(groups.items()):
        if group is None:
            reasons.append(f"shared or unclassified input {path!r}")
        elif path.startswith(("ui-compose/src/main/", "ui-contract/src/main/")) or path in {
            "docs/design/v1/tokens.md", "docs/design/v1/tokens.json",
        }:
            reasons.append(f"Compose or UI contract {path!r}")
        elif path.startswith(("app/src/main/kotlin/", "app/src/main/java/", "app/src/main/res/",
                              "app/src/main/assets/", "app/src/preflight/", "app/src/synthetic/")) or (
            path == "app/src/main/AndroidManifest.xml"
        ):
            reasons.append(f"app navigation, editor, state or fixture {path!r}")
        elif path.startswith(("app/src/androidTest/", "app/src/androidTestPreflight/")):
            reasons.append(f"app instrumentation {path!r}")
    return reasons


def plain_text(path):
    source = Path(path)
    if source.is_symlink() or source.resolve() != source.absolute():
        return False
    if not source.exists():  # deletion
        return True
    if not source.is_file() or os.access(source, os.X_OK):
        return False
    try:
        return "\0" not in source.read_text(encoding="utf-8")
    except UnicodeDecodeError:
        return False


def text_only(paths, revisions):
    # Check both sides, including staged versions replaced again in the worktree.
    fmt = "--format=%(objectmode) %(objectname)"
    objects = set(git("--literal-pathspecs", "ls-files", fmt, "--", *paths).splitlines())
    for rev in revisions:
        objects.update(git("--literal-pathspecs", "ls-tree", fmt, rev, "--", *paths).splitlines())
    for entry in objects:
        mode, oid = entry.split()
        if mode != b"100644":
            return False
        if "\0" in git("cat-file", "blob", oid).decode("utf-8"):
            return False
    return all(map(plain_text, paths))


def prototype_eligible(paths, base, checkout):
    if paths != {PROTOTYPE_A}:
        return False
    source = Path(PROTOTYPE_A)
    try:
        if not plain_text(source) or sha256(source.read_bytes()).hexdigest() != PROTOTYPE_A_DIGEST:
            return False
        fmt = "--format=%(objectmode) %(objectname)"
        objects = set(git("ls-files", fmt, "--", PROTOTYPE_A).splitlines())
        for revision in {base, checkout}:
            objects.update(git("ls-tree", fmt, revision, "--", PROTOTYPE_A).splitlines())
        for entry in objects:
            mode, oid = entry.split()
            if mode != b"100644" or sha256(git("cat-file", "blob", oid)).hexdigest() != PROTOTYPE_A_DIGEST:
                return False
    except (subprocess.CalledProcessError, OSError):
        return False
    return True


def link_targets(text):
    fence = None
    for line in text.splitlines():
        if fence:
            if re.fullmatch(fence + "+", line.strip()):
                fence = None
        elif opening := re.match(r"`{3,}|~{3,}", line.lstrip()):
            fence = opening[0]
        else:
            yield from re.findall(r"\]\(([^)]+)\)", line)


def check_docs(base, paths):
    subprocess.run(["git", "--literal-pathspecs", "diff", "--check", base, "--", *paths],
                   stdout=sys.stderr, check=True)
    # git diff --check omits new local files outside the index.
    for name in git("ls-files", "-zo", "--exclude-standard").split(b"\0"):
        if os.fsdecode(name) in paths:
            check = subprocess.run(["git", "diff", "--no-index", "--check", "--", os.devnull, name],
                                   stdout=sys.stderr)
            if check.returncode not in (0, 1):  # --no-index returns 1 for a clean difference.
                sys.exit(check.returncode)
    names = git("ls-files", "-z", "--cached", "--others", "--exclude-standard")
    files = {os.fsdecode(p) for p in names.split(b"\0") if p}
    removed = {path for path in paths if not Path(path).exists()}
    sources = paths - removed
    if removed:
        # A rename may invalidate a link in an otherwise unchanged guide.
        sources.update(p for p in files if p.endswith(".md") and
                       (p.startswith("docs/") or "/" not in p) and Path(p).is_file() and plain_text(p))
    for path in sorted(sources):
        source = Path(path)
        text = source.read_text(encoding="utf-8")
        for link in link_targets(text):
            url = urlsplit(link)
            if url.scheme or url.netloc or not url.path:
                continue
            target = os.path.normpath(source.parent / unquote(url.path))
            if path not in paths and target not in removed:
                continue
            if target in files and Path(target).is_file():
                continue
            if any(f.startswith(target + "/") for f in files):
                continue
            sys.exit(f"Broken local link in {path!r}: {target!r}")
    print(f"Checked diff and local links for {len(paths)} Markdown paths", file=sys.stderr)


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
    parser.add_argument("--gate", action="store_true", help="check affected documentation and select validation groups")
    parser.add_argument("--local-gate", action="store_true", help="include the local emulator gate")
    parser.add_argument("--prototype-pilot", action="store_true", help="show experimental local eligibility")
    parser.add_argument("--prototype-gate", action="store_true", help=argparse.SUPPRESS)
    args = parser.parse_args()
    if (args.prototype_pilot or args.prototype_gate) and (args.event != "local" or args.gate or args.local_gate):
        parser.error("--prototype-pilot requires the local plan")
    if args.local_gate and args.event != "local":
        parser.error("--local-gate requires a local diff")
    if len(args.refs) != (0 if args.event == "local" else 2):
        parser.error("expected local or EVENT BASE_SHA HEAD_SHA")
    checkout = git("rev-parse", "HEAD").decode().strip()
    merged = args.refs and checkout != args.refs[1]
    if (args.results or args.gate) and merged:
        parents = git("show", "-s", "--format=%P", "HEAD").decode().split()
        if args.event != "pull_request" or parents != args.refs:
            parser.error("checks require the requested head or its GitHub PR merge checkout")
    print("Checkout", checkout, file=sys.stderr)
    diff_known = True
    try:
        base, paths = changes(args.event, args.refs, checkout)
    except (subprocess.CalledProcessError, ValueError) as error:
        print("Full fallback: cannot establish complete diff:", error, file=sys.stderr)
        paths = set()
        diff_known = False
    if args.prototype_gate:
        if diff_known and prototype_eligible(paths, base, checkout):
            print(PROTOTYPE_A_DIGEST, PROTOTYPE_A)
        return
    groups = {path: affected(path) for path in paths}
    selected = set(groups.values())
    documents = {p for p, group in groups.items() if group == "docs"}
    if documents:
        try:
            plain = text_only(documents, {base, checkout, *args.refs})
        except (subprocess.CalledProcessError, UnicodeDecodeError, OSError):
            plain = False
        if not plain:
            selected.add(None)
        elif args.gate or args.local_gate:
            check_docs(args.refs[0] if merged else base, documents)
    docs = selected == {"docs"}
    absent = {m for m in BENCHES if not Path(f"research-tools/{m}/build.gradle.kts").is_file()}
    mode = "full"
    if docs:
        mode = "docs"
    elif paths and selected <= {"docs", *ANDROID} and selected.isdisjoint(absent):
        mode = " ".join(m for m in ANDROID if m in selected)
    if args.event == "local" and not args.gate:
        reasons = android_ui_inputs(groups, diff_known)
        if documents and not plain:
            reasons.append("documentation inputs failed plain-text classification")
        ui = "SKIP"
        if reasons:
            ui = "DEFER" if git("status", "--porcelain", "--untracked-files=all") else "RUN"
        message = f"{ui} android-ui " + ("; ".join(reasons) if reasons else "no affected app UI inputs")
        if ui == "DEFER":
            message += "; required after committing on a clean SHA"
        print(message, file=sys.stderr if args.local_gate else sys.stdout)
        if args.local_gate:
            print(mode)
            print(ui, checkout)
            return
    if args.gate:
        print(mode)
        return
    if args.prototype_pilot:
        eligible = diff_known and prototype_eligible(paths, base, checkout)
        print("Prototype pilot:", "eligible" if eligible else "use changed")
    print("Active gate:", mode)
    print("WinUSB uses its own Windows workflow.")
    planned = set()
    for group in GROUPS:
        if group == "winusb" and not diff_known:
            print("UNKNOWN winusb incomplete diff; check the Windows workflow")
        elif group in absent:
            print("SKIP", group, "module absent")
        elif mode == "full" and group != "winusb":
            planned.add(group)
            print("RUN", group, "full fallback: shared, unknown or unclassified input")
        elif group in selected or (group == "python" and selected != {"docs"}):
            planned.add(group)
            print("RUN", group, "affected inputs" if group != "python" else "keep Python for code changes")
        else:
            print("SKIP", group, "documentation only" if selected == {"docs"} else "no affected inputs")
    if args.results:
        compare_tests(planned, absent)


if __name__ == "__main__":
    main()
