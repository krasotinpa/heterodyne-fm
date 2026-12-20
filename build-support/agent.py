"""Combine routine Codex operations without changing the project's gates."""

import argparse
import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import re
import subprocess
import sys
import tempfile


REPO = "krasotinpa/heterodyne-fm"
API = f"repos/{REPO}"
PROJECT_URLS = {
    f"{scheme}{REPO}{ending}"
    for scheme in ("https://github.com/", "git@github.com:", "ssh://git@github.com/")
    for ending in ("", ".git")
}
REQUIRED_CHECKS = ("python", "android")


class Refusal(Exception):
    pass


def require(condition, message):
    if not condition:
        raise Refusal(message)


def command(*args, capture=True):
    result = subprocess.run(args, check=False, text=True, stdout=subprocess.PIPE if capture else None)
    if result.returncode:
        # Keep arguments such as titles and local paths out of the error summary.
        raise Refusal(f"{Path(args[0]).name} exit {result.returncode}")
    return result.stdout


def git(*args):
    return command("git", *args).rstrip("\n")


def gh(*args):
    return command("gh", *args, "-R", REPO)


def api(endpoint, *, paginated=False):
    args = ("--paginate", "--slurp") if paginated else ()
    return json.loads(command("gh", "api", endpoint, *args))


def pages(endpoint):
    rows = []
    for page in api(endpoint, paginated=True):
        rows.extend(page)
    return rows


def project():
    # Read the configured URL before any insteadOf rewrite.
    urls = git("config", "--get-all", "remote.origin.url").splitlines()
    require(len(urls) == 1 and urls[0] in PROJECT_URLS, f"origin должен указывать на {REPO}")
    return Path(git("rev-parse", "--show-toplevel"))


def check_remote(*options):
    urls = git("remote", "get-url", *options, "--all", "origin").splitlines()
    require(len(urls) == 1 and urls[0] in PROJECT_URLS,
            f"Эффективный адрес origin должен указывать на {REPO}")


def branch_name(branch):
    require(branch.startswith("codex/") and git("check-ref-format", "--branch", branch) == branch,
            "Нужна feature-ветка codex/…")
    return branch


def scope(path):
    candidate = PurePosixPath(path)
    if candidate.is_absolute() or ".." in candidate.parts or not candidate.parts or "\\" in path:
        raise argparse.ArgumentTypeError("укажите путь относительно корня репозитория")
    return candidate.as_posix()


def overlaps(first, second):
    return first == second or first.startswith(second + "/") or second.startswith(first + "/")


def status(args):
    issue = api(f"{API}/issues/{args.issue}")
    user = api("user")["login"]
    blockers = {item["number"] for item in pages(f"{API}/issues/{args.issue}/dependencies/blocked_by?state=open")
                if item["state"] == "open"}
    for line in (issue.get("body") or "").splitlines():
        legacy = re.match(r"^\s*Blocked by:\s*(.*)", line, re.IGNORECASE)
        if legacy:
            for number in re.findall(r"#([0-9]+)\b", legacy[1]):
                if api(f"{API}/issues/{number}")["state"] == "open":
                    blockers.add(int(number))
    conflicts = []
    for pull in pages(f"{API}/pulls?state=open"):
        number = pull["number"]
        files = pages(f"{API}/pulls/{number}/files")
        require(len(files) < 3000, f"Список файлов PR #{number} может быть усечён")
        for file in files:
            for path in {file["filename"], file.get("previous_filename", file["filename"])}:
                if any(overlaps(path, planned) for planned in args.path):
                    conflicts.append({"pr": number, "path": path})
    assignees = sorted(item["login"] for item in issue["assignees"])
    problems = []
    labels = {item["name"] for item in issue["labels"]}
    if issue["state"] != "open" or "ready-for-agent" not in labels or "ready-for-human" in labels:
        problems.append("Issue недоступна для Codex")
    if set(assignees) - {user}:
        problems.append("Чужое назначение")
    if blockers:
        problems.append("Открытый блокер")
    if conflicts:
        problems.append("Пересечение файлов с открытым PR")
    return {
        "issue": args.issue, "user": user, "assignees": assignees,
        "base": git("rev-parse", "origin/main"), "head": git("rev-parse", "HEAD"),
        "branch": git("branch", "--show-current"), "paths": args.path,
        "blockers": sorted(blockers), "conflicts": sorted(conflicts, key=lambda x: (x["pr"], x["path"])),
        "problems": problems,
    }


def start(args, root):
    branch = branch_name(args.branch)
    worktree = args.worktree.resolve()
    require(not worktree.exists(), "Путь worktree уже занят")
    require(not worktree.is_relative_to(root), "Создайте worktree вне текущего рабочего дерева")
    check_remote()
    git("fetch", "origin")
    info = status(args)
    require(not info["problems"], ", ".join(info["problems"]))
    git("worktree", "add", "-b", branch, str(worktree), info["base"])
    if info["user"] not in info["assignees"]:
        try:
            gh("issue", "edit", str(args.issue), "--add-assignee", info["user"])
        except Refusal as error:
            raise Refusal(f"{error}. Worktree создан: {worktree}. Проверьте назначение Issue #{args.issue}") from error
    return {"issue": args.issue, "branch": branch, "worktree": str(worktree), "head": info["base"]}


def current_head(expected, *, clean=True):
    branch = branch_name(git("branch", "--show-current"))
    require(re.fullmatch(r"[0-9a-f]{40}", expected) and git("rev-parse", "HEAD") == expected,
            "SHA HEAD отличается от указанного полного SHA")
    if clean:
        require(not git("status", "--porcelain=v1", "--untracked-files=all"), "Рабочее дерево содержит изменения")
    return branch


def current_base(head, *, allow_equal=False):
    base = git("rev-parse", "origin/main")
    require((allow_equal or base != head) and git("merge-base", base, head) == base,
            "Нужна ветка с изменениями поверх актуальной локальной origin/main")
    return base


REVIEW_FILES = {"manifest.json", "changes.diff", "staged.diff", "checks.json", "requirements.md"}
DIFF_OPTIONS = ("--no-ext-diff", "--no-textconv", "--no-color", "--binary", "--find-renames",
                "--src-prefix=a/", "--dst-prefix=b/")


def digest(content):
    return hashlib.sha256(content).hexdigest()


def worktree_digest(root, name):
    path = root / name
    # Git treats a directory replaced by a symlink as absent below that symlink.
    if path.parent.resolve() != path.parent:
        return None
    if path.is_symlink():
        return digest(os.fsencode(os.readlink(path)))
    if path.is_file():
        with path.open("rb") as source:
            return hashlib.file_digest(source, "sha256").hexdigest()
    return None


def review_state(head, root):
    branch = current_head(head, clean=False)
    base = current_base(head, allow_equal=True)
    env = dict(os.environ, GIT_OPTIONAL_LOCKS="0")

    def snapshot_git(*args, stdin=None):
        config = ("-c", "core.quotePath=true", "-c", "core.splitIndex=false",
                  "-c", "core.fsmonitor=false", "-c", "core.hooksPath=/dev/null")
        return subprocess.check_output(["git", "-C", root, *config, *args], env=env, input=stdin)

    candidates = snapshot_git("ls-files", "-z", "--cached", "--others", "--exclude-standard")
    attributes = snapshot_git("check-attr", "-z", "--stdin", "filter", stdin=candidates)
    require(all(value in (b"unspecified", b"unset") for value in attributes.split(b"\0")[2::3]),
            "Пакет review требует рабочие файлы без Git-фильтров")
    status = snapshot_git("status", "--porcelain=v1", "--untracked-files=all").decode("utf-8")
    staged = snapshot_git("diff", *DIFF_OPTIONS, "--cached", head, "--")
    names = snapshot_git("diff", "--cached", "--name-only", "-z", "--no-renames", head, "--")
    if status:
        names += snapshot_git("ls-files", "-z", "--modified", "--deleted", "--others", "--exclude-standard")
        index = Path(os.fsdecode(snapshot_git("rev-parse", "--path-format=absolute", "--git-path", "index").rstrip(b"\n")))
        objects = os.fsdecode(snapshot_git("rev-parse", "--path-format=absolute", "--git-path", "objects").rstrip(b"\n"))
        with tempfile.TemporaryDirectory() as temp:
            temporary_index = Path(temp) / "index"
            temporary_index.write_bytes(index.read_bytes())
            object_dir = Path(temp) / "objects"
            object_dir.mkdir()
            env.update(GIT_INDEX_FILE=str(temporary_index), GIT_OBJECT_DIRECTORY=str(object_dir),
                       GIT_ALTERNATE_OBJECT_DIRECTORIES=objects)
            snapshot_git("add", "-A", "--", ".")
            changes = snapshot_git("diff", *DIFF_OPTIONS, "--cached", base, "--")
            files = snapshot_git("diff", "--cached", "--name-status", "--find-renames", base, "--")
            names += snapshot_git("diff", "--cached", "--name-only", "-z", "--no-renames", base, "--")
    else:
        changes = snapshot_git("diff", *DIFF_OPTIONS, f"{base}...{head}", "--")
        files = snapshot_git("diff", "--name-status", "--find-renames", f"{base}...{head}", "--")
        names += snapshot_git("diff", "--name-only", "-z", "--no-renames", f"{base}...{head}", "--")
    require(changes or staged or status, "В пакете review нет изменений")
    manifest = {
        "base": base, "head": head, "branch": branch, "status": status.splitlines(),
        "files": files.decode("utf-8").splitlines(), "schema": 1,
        "worktree_sha256": {os.fsdecode(name): worktree_digest(root, os.fsdecode(name))
                            for name in sorted(set(names.split(b"\0")) - {b""})},
        "package_dependencies": "Compare base and proposed imports/build dependencies using changes.diff and source.",
    }
    return manifest, changes, staged


def check_summary(content):
    report = json.loads(content)
    require(isinstance(report, dict) and isinstance(report.get("checks"), list) and report["checks"]
            and isinstance(report.get("limitations"), list)
            and all(isinstance(item, str) and item.strip() for item in report["limitations"]),
            "checks.json должен содержать checks и limitations")
    for item in report["checks"]:
        require(isinstance(item, dict) and set(item) == {"command", "exit_code", "result"}
                and type(item["exit_code"]) is int
                and all(isinstance(item[key], str) and item[key].strip() for key in ("command", "result")),
                "Для каждой проверки укажите command, exit_code и result")
    require(set(report) == {"checks", "limitations"}, "Лишние поля в checks.json")
    return report


def checksum_list(contents):
    return "".join(f"{digest(content)}  {name}\n" for name, content in sorted(contents.items())).encode()


def review(args, root):
    parent = root / ".scratch/review"
    require(parent.resolve() == parent and parent.parent.resolve() == parent.parent,
            "Каталог пакета должен находиться в .scratch/review текущего worktree")
    state = review_state(args.head, root)
    manifest, changes, staged = state
    if args.verify:
        require(args.digest and re.fullmatch(r"[0-9a-f]{64}", args.digest),
                "--verify требует исходный SHA-256 пакета в --digest")
        require(not (args.requirements or args.checks or args.snapshot or args.sanitized),
                "--verify принимает только пакет и его контрольную сумму")
        package = args.verify.resolve()
        require(package.parent == parent, "Укажите пакет из .scratch/review")
        require(all(item.is_file() and not item.is_symlink() for item in package.iterdir()),
                "В пакете допустимы только обычные файлы")
        contents = {item.name: item.read_bytes() for item in package.iterdir()}
        sums = contents.pop("files.sha256", None)
        require(REVIEW_FILES <= contents.keys() and sums == checksum_list(contents),
                "Пакет review неполон или изменён")
        recorded = json.loads(contents["manifest.json"])
        snapshots = recorded.pop("snapshots", None)
        require(isinstance(snapshots, list) and all(isinstance(name, str) for name in snapshots)
                and set(contents) - REVIEW_FILES == set(snapshots),
                "Список снимков не соответствует пакету")
        require((recorded, contents["changes.diff"], contents["staged.diff"]) == state,
                "Пакет review устарел")
        require(args.digest == digest(sums), "Контрольная сумма пакета изменилась")
    else:
        require(not args.digest, "--digest применяется с --verify")
        require(args.requirements and args.checks and args.sanitized,
                "Передайте --requirements, --checks и подтвердите обезличивание через --sanitized")
        requirements = args.requirements.read_bytes()
        require(requirements.decode("utf-8").strip(), "Файл требований пуст")
        report = check_summary(args.checks.read_bytes())
        contents = {"changes.diff": changes, "staged.diff": staged,
                    "requirements.md": requirements, "checks.json": json.dumps(report, ensure_ascii=False).encode()}
        for number, path in enumerate(args.snapshot, 1):
            content = path.read_bytes()
            require(content.startswith(b"\x89PNG\r\n\x1a\n"), "Снимки должны быть в PNG")
            contents[f"snapshot-{number}.png"] = content
        package_manifest = dict(manifest, snapshots=sorted(contents.keys() - REVIEW_FILES))
        contents["manifest.json"] = json.dumps(package_manifest, indent=2).encode()
        # Exclude the archive itself even when called from a repository with unusual ignore rules.
        result = subprocess.run(["git", "-C", root, "check-ignore", "-q", "--no-index",
                                 ".scratch/review/package/manifest.json"], check=False)
        require(result.returncode == 0, "Каталог .scratch/review должен быть исключён правилами Git")
        require(review_state(args.head, root) == state, "Рабочее дерево изменилось при сборке пакета")
        sums = checksum_list(contents)
        parent.mkdir(parents=True, exist_ok=True)
        with tempfile.TemporaryDirectory(dir=parent, prefix=".assembling-") as temp:
            folder = Path(temp)
            for name, content in (contents | {"files.sha256": sums}).items():
                path = folder / name
                path.write_bytes(content)
                path.chmod(0o400)
            package = parent / f"package-{folder.name.removeprefix('.assembling-')}"
            folder.rename(package)
            package.chmod(0o500)
    return {"package": str(package.relative_to(root)), "base": manifest["base"], "head": args.head,
            "sha256": digest(sums)}


def pr(args):
    require(args.body_file.is_file(), "Укажите существующий файл описания PR")
    check_remote()
    check_remote("--push")
    git("fetch", "origin")
    branch = current_head(args.head)
    current_base(args.head)
    target = f"refs/heads/{branch}"
    git("push", "origin", f"{args.head}:{target}")
    current_head(args.head)
    return {"head": args.head, "pr": gh("pr", "create", "--base", "main", "--head", branch,
                                       "--title", args.title, "--body-file", str(args.body_file.resolve())).strip()}


def ci(args):
    fields = "headRefOid,headRefName,baseRefName,isCrossRepository"
    pull = json.loads(gh("pr", "view", str(args.pr), "--json", fields))
    require(re.fullmatch(r"[0-9a-f]{40}", args.head) and pull["headRefOid"] == args.head,
            "SHA PR отличается от указанного полного SHA")
    branch = current_head(args.head)
    require(not pull["isCrossRepository"] and pull["baseRefName"] == "main" and pull["headRefName"] == branch,
            "PR должен идти из текущей ветки проекта в main")
    checks = [
        check for page in api(f"{API}/commits/{args.head}/check-runs?filter=latest", paginated=True)
        for check in page["check_runs"]
        if check["head_sha"] == args.head and (check.get("app") or {}).get("slug") == "github-actions"
    ]
    require(json.loads(gh("pr", "view", str(args.pr), "--json", fields)) == pull,
            "SHA или направление PR изменились во время проверки")
    current_head(args.head)
    outcomes = {}
    for name in REQUIRED_CHECKS:
        matches = [check for check in checks if check["name"] == name]
        outcomes[name] = (
            matches[0]["conclusion"] if len(matches) == 1 and matches[0]["status"] == "completed" else None
        )
    return {"pr": args.pr, "head": args.head, "checks": outcomes}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="action", required=True)
    for name in ("status", "start"):
        item = sub.add_parser(name)
        item.add_argument("issue", type=int)
        item.add_argument("--path", required=True, action="append", type=scope)
        if name == "start":
            item.add_argument("--branch", required=True)
            item.add_argument("--worktree", required=True, type=Path)
    sub.add_parser("check")
    for name in ("review", "pr", "ci"):
        item = sub.add_parser(name)
        item.add_argument("--head", required=True)
        if name == "review":
            item.add_argument("--requirements", type=Path)
            item.add_argument("--checks", type=Path)
            item.add_argument("--snapshot", action="append", default=[], type=Path)
            item.add_argument("--sanitized", action="store_true")
            item.add_argument("--verify", type=Path)
            item.add_argument("--digest")
        elif name == "pr":
            item.add_argument("--title", required=True)
            item.add_argument("--body-file", required=True, type=Path)
        elif name == "ci":
            item.add_argument("pr", type=int)
    args = parser.parse_args()
    try:
        root = project()
        if args.action == "check":
            branch_name(git("branch", "--show-current"))
            # Preserve the native validator output and exit contract, including DEFER.
            return subprocess.run([root / "build-support/validate.sh", "changed"], cwd=root).returncode
        if args.action == "start":
            result = start(args, root)
        elif args.action == "review":
            result = review(args, root)
        else:
            result = {"status": status, "pr": pr, "ci": ci}[args.action](args)
        print(json.dumps(result, ensure_ascii=False))
        if args.action == "status":
            return int(bool(result["problems"]))
        if args.action == "ci" and any(outcome != "success" for outcome in result["checks"].values()):
            print("Нет успешных обязательных проверок: " + ", ".join(
                name for name, result in result["checks"].items() if result != "success"
            ), file=sys.stderr)
            return 1
        return 0
    except (Refusal, ValueError, OSError, KeyError, subprocess.CalledProcessError) as error:
        print(f"agent: {error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
