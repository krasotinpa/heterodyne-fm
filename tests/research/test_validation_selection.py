import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest


SUPPORT = Path(__file__).resolve().parents[2] / "build-support"
BENCHES = {"motion-hu", "sdr-hu", "sdr-bench"}


class ValidationSelectionTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory(prefix="plan fixture ")
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        # Do not inherit a developer's Git directory, index, signing settings or hooks.
        self.env = {k: v for k, v in os.environ.items() if not k.startswith("GIT_")}
        self.env.update(GIT_CONFIG_GLOBAL=os.devnull, GIT_CONFIG_NOSYSTEM="1")
        self.git("init", "-q")
        self.git("config", "user.name", "Fixture")
        self.git("config", "user.email", "fixture@example.invalid")
        (self.root / "build-support").mkdir()
        for name in ("validate.sh", "validation_selection.py"):
            shutil.copy(SUPPORT / name, self.root / "build-support")
        self.write("gradlew", "#!/bin/sh\ntouch invoked\nexit 55\n").chmod(0o755)
        self.write("docs/acceptance/report.md")
        for module in BENCHES:
            self.write(f"research-tools/{module}/build.gradle.kts")
        self.base = self.commit()
        self.git("update-ref", "refs/remotes/origin/main", self.base)

    def write(self, name, data="fixture"):
        path = self.root / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(data)
        return path

    def git(self, *args):
        return subprocess.check_output(["git", *args], cwd=self.root, env=self.env, text=True).strip()

    def commit(self):
        self.git("add", ".")
        self.git("commit", "-qm", "fixture")
        return self.git("rev-parse", "HEAD")

    def plan(self, *args):
        return subprocess.run(["bash", "build-support/validate.sh", "plan", *args],
                              cwd=self.root, env=self.env, text=True, capture_output=True)

    def assertPlan(self, expected, *args):
        result = self.plan(*args)
        self.assertEqual(0, result.returncode, result.stderr)
        lines = result.stdout.splitlines()
        self.assertEqual(expected, {line.split()[1] for line in lines if line.startswith("RUN ")}, lines)
        for group in {"python", "product", "winusb"} | BENCHES:
            if group not in expected:
                self.assertTrue(any(line.startswith(f"SKIP {group} ") for line in lines), lines)
        self.assertFalse((self.root / "invoked").exists())
        return result.stdout

    def test_docs_plan_does_not_run_the_gate(self):
        self.write("docs/acceptance/report.md", "updated")
        self.assertPlan(set())

    def test_isolated_benches_product_and_special_inputs(self):
        cases = {
            "docs/test-plan.md": set(),
            "docs/design/v1/tokens.md": {"python", "product"},
            "docs/design/v1/tokens.json": {"python", "product"},
            "docs/architecture/ui-contract-spec.md": {"python", "product"},
            "docs/plans/g4-2-windows-plan.md": {"python"},
            "research-tools/sdr-bench-windows/cycle.c": {"python", "winusb"},
            "app/src/main/jni/sdr6.c": {"python", "product"},
            "app/src/gpsCheck/AndroidManifest.xml": {"python", "product"},
            "ui-compose/src/test/resources/screenshots/test.png": {"python", "product"},
            "third_party/rtl/fm.c": {"python", "product"},
            "tests/build_version/test_version_name.py": {"python"},
        }
        for module in BENCHES:
            cases[f"research-tools/{module}/src/name with spaces.kt"] = {"python", module}
        for path, groups in cases.items():
            with self.subTest(path=path):
                file = self.write(path)
                self.assertPlan(groups)
                file.unlink()

    def test_local_branch_index_worktree_and_new_files_are_unioned(self):
        self.write("app/src/new.kt")
        self.commit()
        self.write("research-tools/motion-hu/src/one.kt")
        self.git("add", ".")
        self.write("research-tools/sdr-hu/build.gradle.kts", "edited")
        self.write("research-tools/sdr-bench/src/tab\tand\nnewline.kt")
        self.assertPlan({"python", "product", *BENCHES})

    def test_rename_checks_both_sides_and_deleting_a_module_keeps_no_dangling_task(self):
        file = self.write("research-tools/sdr-hu/src/file.kt")
        self.git("update-ref", "refs/remotes/origin/main", self.commit())
        target = self.root / "research-tools/motion-hu/new.kt"
        file.rename(target)
        self.git("add", ".")
        self.assertPlan({"python", "sdr-hu", "motion-hu"})
        target.unlink()
        self.git("add", ".")
        self.assertPlan({"python", "sdr-hu"})
        shutil.rmtree(self.root / "research-tools/sdr-hu")
        self.assertPlan({"python", "product", "motion-hu", "sdr-bench", "winusb"})

    def test_empty_unknown_and_shared_inputs_require_full_validation(self):
        full = {"python", "product", "winusb", *BENCHES}
        self.assertPlan(full)
        for path in ("unknown.md", "docs/new/unknown.md", "docs/research/command-catalog.md",
                     "settings.gradle.kts", "gradle/libs.versions.toml", ".github/workflows/ci.yml",
                     "build-support/version_name.py", "ui-contract/src/testFixtures/x.kt",
                     "research-tools/sdr6-winusb-cycle/fm.c"):
            with self.subTest(path=path):
                file = self.write(path)
                self.assertPlan(full)
                file.unlink()
        self.write("build-support/validate.sh", (SUPPORT / "validate.sh").read_text() + "\n")
        self.assertPlan(full)

    def test_pr_uses_merge_base_and_push_uses_the_entire_range(self):
        self.write("research-tools/motion-hu/src/one.kt")
        self.commit()
        self.write("docs/acceptance/more.md")
        head = self.commit()
        self.git("checkout", "-q", "--detach", self.base)
        self.write("app/src/new.kt")
        base_tip = self.commit()
        self.assertPlan({"python", "motion-hu"}, "pull_request", base_tip, head)
        self.assertPlan({"python", "motion-hu"}, "push", self.base, head)
        # A non-fast-forward push also removes the product change from base_tip.
        self.assertPlan({"python", "product", "motion-hu"}, "push", base_tip, head)

    def test_missing_base_expands_the_plan_and_unexpected_failure_is_not_success(self):
        self.write("docs/acceptance/more.md")
        self.git("update-ref", "-d", "refs/remotes/origin/main")
        full = {"python", "product", "winusb", *BENCHES}
        self.assertIn("fallback", self.assertPlan(full))
        self.assertPlan(full, "push", "0" * 40, self.base)
        self.assertNotEqual(0, self.plan("push", self.base).returncode)
        self.write("build-support/validation_selection.py", "raise RuntimeError('broken classifier')")
        self.assertNotEqual(0, self.plan().returncode)
        self.assertFalse((self.root / "invoked").exists())

    def test_comparison_distinguishes_selected_results_from_extra_and_missing_variants(self):
        self.write("research-tools/motion-hu/src/one.kt")
        head = self.commit()
        xml = '<testsuite tests="4" failures="0" errors="0" skipped="1" time="1.25"/>'
        for module in ("app", "research-tools/motion-hu"):
            self.write(f"{module}/build/test-results/testDebugUnitTest/TEST-case.xml", xml)
        result = self.plan("push", self.base, head, "--results")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn("SELECTED motion-hu testDebugUnitTest 4 0 0 1 1.250", result.stdout)
        self.assertIn("EXTRA app testDebugUnitTest 4 0 0 1 1.250", result.stdout)
        self.assertIn("EXTRA app testPreflightUnitTest NO-REPORT", result.stdout)
        self.assertNotIn("NO-REPORT", self.plan().stdout)

    def test_comparison_requires_matching_head_or_pr_merge(self):
        self.write("app/src/new.kt")
        head = self.commit()
        self.git("checkout", "-q", "--detach", self.base)
        self.write("docs/acceptance/more.md")
        base_tip = self.commit()
        for event in ("push", "pull_request"):
            result = self.plan(event, base_tip, head, "--results")
            self.assertNotEqual(0, result.returncode)
            self.assertNotIn("JUnit XML", result.stdout)
        self.git("merge", "-qm", "merge fixture", head)
        self.assertPlan({"python", "product"}, "pull_request", base_tip, head, "--results")
        self.assertNotEqual(0, self.plan("pull_request", self.base, head, "--results").returncode)

    def test_deleted_bench_does_not_contribute_stale_results(self):
        (self.root / "research-tools/sdr-hu/build.gradle.kts").unlink()
        self.write("research-tools/sdr-hu/build/test-results/testDebugUnitTest/TEST-case.xml",
                   '<testsuite tests="4" failures="0" errors="0" skipped="0" time="1.25"/>')
        result = self.plan("--results")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn("SKIP sdr-hu module absent", result.stdout)
        self.assertNotIn("sdr-hu testDebugUnitTest", result.stdout)
