"""Exercise the project CLI with real Git and an offline GitHub substitute."""

import json
import os
import shutil
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest


AGENT = Path(__file__).resolve().parents[2] / "build-support/agent.py"
REPO = "repos/krasotinpa/heterodyne-fm"
BRANCH = "codex/458-cli"


class AgentTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.repo = self.root / "repo"
        self.repo.mkdir()
        self.env = dict(os.environ, PATH=f"{self.root}:{os.environ['PATH']}",
                        GIT_CONFIG_GLOBAL=os.devnull, GIT_CONFIG_SYSTEM=os.devnull)
        self.git("init", "-b", "main")
        self.git("-c", "user.name=Test", "-c", "user.email=test@example.com",
                 "commit", "--allow-empty", "-m", "base")
        self.git("remote", "add", "origin", "https://github.com/krasotinpa/heterodyne-fm.git")
        self.sha = self.git("rev-parse", "HEAD").strip()
        self.git("update-ref", "refs/remotes/origin/main", self.sha)
        # Keep the canonical URL visible to the CLI while routing fetch and push locally.
        origin = str(self.root / "origin")
        self.git("clone", "--bare", ".", origin)
        # Redirect only the network operations. Remote URL inspection still uses real Git.
        git = self.root / "git"
        git.write_text("#!" + sys.executable + "\n" + f"""
import os
import subprocess
import sys
exe = {shutil.which("git")!r}
args = sys.argv[1:]
if args[0] in ("fetch", "push"):
    flags = ["--push"] if args[0] == "push" else []
    urls = subprocess.check_output([exe, "remote", "get-url", *flags, "--all", "origin"], text=True)
    if urls.splitlines() != ["https://github.com/krasotinpa/heterodyne-fm.git"]:
        sys.exit("test Git transport refused non-fixture destination")
    args[:0] = ["-c", "url." + {origin!r} + ".insteadOf=https://github.com/krasotinpa/heterodyne-fm.git"]
os.execv(exe, [exe, *args])
""")
        git.chmod(0o755)
        self.data = self.root / "data.json"
        self.log = self.root / "gh.log"
        gh = self.root / "gh"
        gh.write_text("#!" + sys.executable + "\n" + """
import json
from pathlib import Path
import sys
root = Path(__file__).parent
args = sys.argv[1:]
if '--body-file' in args:
    args.append(Path(args[args.index('--body-file') + 1]).read_text())
with (root / 'gh.log').open('a') as log:
    print(json.dumps(args), file=log)
data = json.loads((root / 'data.json').read_text())
for prefix, response in data:
    if args[:len(prefix)] == prefix:
        if response == 'fail':
            print('external error', file=sys.stderr)
            sys.exit(7)
        print(json.dumps(response))
        break
else:
    sys.exit(9)
""")
        gh.chmod(0o755)
        self.issue = {"state": "open", "labels": [{"name": "ready-for-agent"}], "assignees": [], "body": ""}
        self.blockers = []
        self.pulls = []
        self.responses = []

    def git(self, *args):
        return subprocess.check_output(["git", *args], cwd=self.repo, env=self.env, text=True,
                                       stderr=subprocess.DEVNULL)

    def cli(self, *args):
        fixture = [
            (["api", f"{REPO}/issues/458"], self.issue),
            (["api", "user"], {"login": "codex"}),
            (["api", f"{REPO}/issues/458/dependencies/blocked_by?state=open"], [self.blockers]),
            (["api", f"{REPO}/pulls?state=open"], [self.pulls]),
            *self.responses,
        ]
        self.data.write_text(json.dumps(fixture))
        return subprocess.run([sys.executable, AGENT, *args], cwd=self.repo, env=self.env,
                              text=True, capture_output=True)

    def test_status_is_read_only_and_reports_base(self):
        result = self.cli("status", "458", "--path", "docs/new.md")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(json.loads(result.stdout)["base"], self.sha)
        self.assertFalse(any("edit" in line for line in self.log.read_text().splitlines()))

    def test_status_and_start_reject_foreign_owner_blockers_and_conflicts(self):
        self.issue["assignees"] = [{"login": "other"}]
        problems = ["назначение", "блокер", "пересечение"]
        for problem in problems:
            with self.subTest(problem=problem):
                result = self.cli("start", "458", "--path", "docs/new.md",
                                  "--branch", BRANCH, "--worktree", str(self.root / "work"))
                self.assertEqual(result.returncode, 1, result.stderr)
                self.assertIn(problem, result.stderr.lower())
                self.assertFalse((self.root / "work").exists())
            if problem == "назначение":
                self.issue["assignees"] = []
                self.blockers = [{"number": 123, "state": "open"}]
            else:
                self.blockers = []
                self.pulls = [{"number": 99, "head": {"ref": "other", "repo": {"full_name": "fork/test"}}}]
                self.responses = [(["api", f"{REPO}/pulls/99/files"],
                                   [[{"filename": "other.md", "previous_filename": "docs/new.md"}]])]
        self.assertFalse(any("edit" in line for line in self.log.read_text().splitlines()))

    def test_start_fetches_creates_and_claims(self):
        self.responses = [(["issue", "edit"], "claimed")]
        worktree = self.root / "work"
        result = self.cli("start", "458", "--path", "docs", "--branch", BRANCH,
                          "--worktree", str(worktree))
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertTrue((worktree / ".git").exists())
        self.assertEqual(json.loads(result.stdout)["head"], self.sha)
        self.assertIn("--add-assignee", self.log.read_text())

    def test_review_rejects_main_and_mismatched_sha(self):
        result = self.cli("review", "--head", self.sha)
        self.assertEqual(result.returncode, 1, result.stderr)
        self.assertIn("ветк", result.stderr.lower())
        self.git("switch", "-c", BRANCH)
        result = self.cli("review", "--head", "0" * 40)
        self.assertEqual(result.returncode, 1, result.stderr)
        self.assertIn("SHA", result.stderr)

    def test_review_package_captures_dirty_and_committed_changes(self):
        def commit(message):
            self.git("-c", "user.name=Test", "-c", "user.email=test@example.com",
                     "commit", "-m", message)
            return self.git("rev-parse", "HEAD").strip()

        self.git("switch", "-c", BRANCH)
        for name in ("old.txt", "deleted.txt", "edited.txt"):
            (self.repo / name).write_text(name + "\n")
        (self.repo / ".gitignore").write_text(".scratch/\nraw/\n")
        (self.repo / ".gitattributes").write_text("*.txt text eol=lf\n")
        self.git("add", ".")
        base = commit("review base")
        self.git("update-ref", "refs/remotes/origin/main", base)
        self.git("mv", "old.txt", "new.txt")
        (self.repo / "deleted.txt").unlink()
        (self.repo / "edited.txt").write_text("staged change\n")
        self.git("add", "edited.txt")
        (self.repo / "edited.txt").write_text("unstaged change\n")
        (self.repo / "golden.png").write_bytes(b"\x00golden")
        (self.repo / "raw").mkdir()
        (self.repo / "raw/private.txt").write_text("PRIVATE_CAPTURE")
        requirements = self.root / "requirements.md"
        requirements.write_text("Issue #462 acceptance criteria\n")
        checks = self.root / "checks.json"
        checks.write_text(json.dumps({
            "checks": [{"command": "test", "exit_code": 0, "result": "passed"}],
            "limitations": ["Fixture only"],
        }))
        snapshot = self.root / "example.png"
        snapshot.write_bytes(bytes.fromhex("89504e470d0a1a0a") + b"example")
        flags = ("--requirements", str(requirements), "--checks", str(checks), "--sanitized",
                 "--snapshot", str(snapshot))
        status = self.git("status", "--porcelain")
        index = (self.repo / ".git/index").read_bytes()
        refs = self.git("show-ref")
        objects = self.git("count-objects", "-v")
        result = self.cli("review", "--head", base, *flags)
        self.assertEqual(result.returncode, 0, result.stderr)
        package_info = json.loads(result.stdout)
        package = self.repo / package_info["package"]
        verify = ("--verify", str(package), "--digest", package_info["sha256"])
        self.assertEqual(self.git("status", "--porcelain"), status)
        self.assertEqual((self.repo / ".git/index").read_bytes(), index)
        self.assertEqual(self.git("show-ref"), refs)
        self.assertEqual(self.git("count-objects", "-v"), objects)
        self.assertEqual((package / "snapshot-1.png").read_bytes(), snapshot.read_bytes())
        self.assertEqual(package.stat().st_mode & 0o777, 0o500)
        self.assertEqual(self.cli("review", "--head", base, "--verify", str(package),
                                  "--digest", "0" * 64).returncode, 1)
        patch = (package / "changes.diff").read_text()
        for content in ("rename from old.txt", "deleted file mode", "+unstaged change", "GIT binary patch"):
            self.assertIn(content, patch)
        self.assertIn("+staged change", (package / "staged.diff").read_text())
        self.assertTrue(all(b"PRIVATE_CAPTURE" not in file.read_bytes() for file in package.iterdir()))
        self.assertEqual(self.cli("review", "--head", base, *verify).returncode, 0)
        with self.subTest("original digest required"):
            self.assertEqual(self.cli("review", "--head", base, "--verify", str(package)).returncode, 1)
        with self.subTest("raw line ending changes make the package stale"):
            (self.repo / "edited.txt").write_bytes(b"unstaged change\r\n")
            self.assertEqual(self.cli("review", "--head", base, *verify).returncode, 1)
        (self.repo / "edited.txt").write_bytes(b"unstaged change\n")
        (self.repo / "golden.png").write_bytes(b"\x00changed")
        self.assertEqual(self.cli("review", "--head", base, *verify).returncode, 1)
        self.git("add", "-A")
        head = commit("review change")
        self.assertEqual(self.cli("review", "--head", head, *verify).returncode, 1)
        result = self.cli("review", "--head", head, *flags)
        self.assertEqual(result.returncode, 0, result.stderr)
        package_info = json.loads(result.stdout)
        package = self.repo / package_info["package"]
        verify = ("--verify", str(package), "--digest", package_info["sha256"])
        self.assertTrue((package / "files.sha256").is_file())
        self.assertEqual(self.cli("review", "--head", head, *verify).returncode, 0)
        package.chmod(0o700)
        (package / "checks.json").unlink()
        self.assertEqual(self.cli("review", "--head", head, *verify).returncode, 1)

    def test_review_refuses_worktree_filters_before_git_can_run_them(self):
        self.git("switch", "-c", BRANCH)
        self.git("config", "filter.review-test.clean", "touch .scratch/filter-ran; cat")
        (self.repo / ".scratch").mkdir()
        (self.repo / ".gitignore").write_text(".scratch/\n")
        (self.repo / ".gitattributes").write_text("output.txt filter=review-test\n")
        (self.repo / "output.txt").write_text("content\n")
        result = self.cli("review", "--head", self.sha, "--verify", ".scratch/review/package",
                          "--digest", "0" * 64)
        self.assertEqual(result.returncode, 1, result.stderr)
        self.assertFalse((self.repo / ".scratch/filter-ran").exists())
        self.assertIn("фильтр", result.stderr)

    def test_pr_passes_literal_body_as_file(self):
        self.git("switch", "-c", BRANCH)
        self.git("-c", "user.name=Test", "-c", "user.email=test@example.com",
                 "commit", "--allow-empty", "-m", "change")
        head = self.git("rev-parse", "HEAD").strip()
        body_path = self.root / "body.md"
        marker = self.root / "executed"
        body = f"`touch {marker}` and $(touch {marker})\n"
        body_path.write_text(body)
        self.responses = [(["pr", "create"], "PR created")]
        result = self.cli("pr", "--head", head, "--title", "Test", "--body-file", str(body_path))
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(json.loads(self.log.read_text().splitlines()[-1])[-1], body)
        self.assertFalse(marker.exists())

    def test_pr_rejects_foreign_push_and_fetch_destinations(self):
        self.git("switch", "-c", BRANCH)
        self.git("-c", "user.name=Test", "-c", "user.email=test@example.com",
                 "commit", "--allow-empty", "-m", "change")
        head = self.git("rev-parse", "HEAD").strip()
        body_path = self.root / "body.md"
        body_path.write_text("Test")
        destination = "https://github.com/other/heterodyne-fm.git"
        # Logging Git also verifies the refusal happened before fetch, push or creating a PR.
        git = self.root / "git"
        git.write_text(git.read_text().replace("os.execv(exe, [exe, *args])", """
with open(sys.argv[0] + ".log", "a") as log:
    print(sys.argv[1], file=log)
os.execv(exe, [exe, *args])
"""))
        git_log = self.root / "git.log"
        for key, value in [
            ("remote.origin.pushurl", destination),
            (f"url.{destination}.pushInsteadOf", "https://github.com/krasotinpa/heterodyne-fm.git"),
            (f"url.{destination}.insteadOf", "https://github.com/krasotinpa/heterodyne-fm.git"),
        ]:
            with self.subTest(key=key):
                self.git("config", key, value)
                git_log.write_text("")
                result = self.cli("pr", "--head", head, "--title", "Test", "--body-file", str(body_path))
                self.assertEqual(result.returncode, 1, result.stderr)
                self.assertIn("origin", result.stderr)
                self.assertFalse({"fetch", "push"} & set(git_log.read_text().splitlines()))
                self.assertFalse(self.log.exists())
                self.git("config", "--unset", key)

    def test_external_refusal_reports_exit_code(self):
        self.responses = [(["pr", "view"], "fail")]
        result = self.cli("ci", "99", "--head", self.sha)
        self.assertEqual(result.returncode, 1, result.stderr)
        self.assertIn("exit 7", result.stderr)
        self.assertIn("external error", result.stderr)

    def test_ci_requires_both_checks_from_current_sha(self):
        self.git("switch", "-c", BRANCH)
        pr = {"headRefOid": self.sha, "headRefName": BRANCH, "baseRefName": "main",
              "isCrossRepository": False}
        check = {"name": "python", "head_sha": self.sha, "app": {"slug": "github-actions"},
                 "status": "completed", "conclusion": "success"}
        android = dict(check, name="android", head_sha="0" * 40)
        checks = [check, android]
        self.responses = [(["pr", "view"], pr),
                          (["api", f"{REPO}/commits/{self.sha}/check-runs?filter=latest"], [{"check_runs": checks}])]
        result = self.cli("ci", "99", "--head", self.sha)
        self.assertEqual(result.returncode, 1, result.stderr)
        self.assertIn("android", result.stderr)
        android["head_sha"] = self.sha
        result = self.cli("ci", "99", "--head", self.sha)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(json.loads(result.stdout)["head"], self.sha)
        pr["headRefOid"] = "0" * 40
        result = self.cli("ci", "99", "--head", self.sha)
        self.assertEqual(result.returncode, 1, result.stderr)
        self.assertIn("SHA", result.stderr)
