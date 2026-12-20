from hashlib import sha256
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest


SUPPORT = Path(__file__).resolve().parents[2] / "build-support"
BENCHES = {"motion-hu", "sdr-hu", "sdr-bench"}
FULL = {"python", "product", *BENCHES}


class ValidationSelectionTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory(prefix="plan fixture ")
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        # Do not inherit a developer's Git directory, index, signing settings or hooks.
        self.env = {k: v for k, v in os.environ.items() if not k.startswith("GIT_")}
        self.env.pop("PREFLIGHT_MANIFEST", None)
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

    def assertPlan(self, expected, *args, missing_base=False):
        result = self.plan(*args)
        self.assertEqual(0, result.returncode, result.stderr)
        lines = result.stdout.splitlines()
        self.assertEqual(expected, {line.split()[1] for line in lines if line.startswith("RUN ")}, lines)
        for group in {"python", "product", "winusb"} | BENCHES:
            if group == "winusb" and missing_base:
                self.assertIn("UNKNOWN winusb", result.stdout)
                self.assertNotIn("SKIP winusb", result.stdout)
            elif group not in expected:
                self.assertTrue(any(line.startswith(f"SKIP {group} ") for line in lines), lines)
        self.assertFalse((self.root / "invoked").exists())
        return result.stdout

    def test_prototype_pilot_keeps_active_gate_and_rejects_mixed_inputs(self):
        path = "docs/design/v2/efir-a.prototype.html"
        fixture = self.write(path, "<html>offline fixture</html>")
        selector = self.root / "build-support/validation_selection.py"
        audited_digest = "15fb9da4dfd2c00fa07a9315422fde6e5613c6e8c0cdff9b4ec5a6d810895cef"
        selector.write_text(selector.read_text().replace(audited_digest, sha256(fixture.read_bytes()).hexdigest()))
        # The standalone test repository treats the selector as part of the base.
        self.git("add", "build-support/validation_selection.py")
        self.git("commit", "--allow-empty", "-qm", "test-specific digest")
        self.git("update-ref", "refs/remotes/origin/main", "HEAD")

        self.assertIn("Active gate: full", self.assertPlan(FULL))
        self.assertIn("Prototype pilot: eligible", self.assertPlan(FULL, "--prototype-pilot"))
        environment = dict(self.env, CHROMIUM_EXECUTABLE="/missing-chromium", PLAYWRIGHT_MODULE="/missing-playwright")
        result = subprocess.run(["bash", "build-support/validate.sh", "prototype"],
                                cwd=self.root, env=environment, text=True, capture_output=True)
        self.assertEqual(2, result.returncode)
        self.assertIn("Set CHROMIUM_EXECUTABLE", result.stderr)
        self.assertIn("Prototype pilot: eligible", result.stdout)
        for mixed_path in ("app/src/main/Screen.kt", "unknown.html"):
            mixed = self.write(mixed_path)
            self.assertIn("Prototype pilot: use changed", self.assertPlan(FULL, "--prototype-pilot"))
            mixed.unlink()
        self.git("add", path)
        fixture.write_text("<html>unknown</html>")
        self.assertIn("Prototype pilot: use changed", self.assertPlan(FULL, "--prototype-pilot"))
        self.git("add", path)
        fixture.write_text("<html>offline fixture</html>")
        self.assertIn("Prototype pilot: use changed", self.assertPlan(FULL, "--prototype-pilot"))
        self.git("add", path)
        fixture.chmod(0o755)
        self.assertIn("Prototype pilot: use changed", self.assertPlan(FULL, "--prototype-pilot"))
        fixture.unlink()
        (self.root / path).symlink_to(self.write(".git/prototype-copy", "<html>offline fixture</html>"))
        self.assertIn("Prototype pilot: use changed", self.assertPlan(FULL, "--prototype-pilot"))
        self.git("update-ref", "-d", "refs/remotes/origin/main")
        self.assertIn("Prototype pilot: use changed", self.assertPlan(FULL, "--prototype-pilot", missing_base=True))

    def test_docs_plan_does_not_run_the_gate(self):
        self.write("docs/acceptance/report.md", "updated")
        self.assertPlan(set())

    def test_ui_plan_explains_full_diff_and_defers_dirty_tree(self):
        for path in ("ui-compose/src/main/ParkingScreen.kt",
                     "app/src/main/kotlin/fm/heterodyne/app/MainActivity.kt",
                     "app/src/main/kotlin/fm/heterodyne/app/StationsSession.kt",
                     "app/src/androidTestPreflight/Run4UiTest.kt",
                     "build-support/validate.sh.extra"):
            file = self.write(path)
            self.assertIn("DEFER android-ui", self.plan().stdout)
            self.assertIn(path, self.plan().stdout)
            file.unlink()
        self.write("docs/acceptance/report.md", "updated")
        self.assertIn("SKIP android-ui", self.plan().stdout)

    def test_synthetic_receiver_inputs_require_android_ui(self):
        self.write("app/src/synthetic/kotlin/FakeModuleTransport.kt")
        self.assertIn("DEFER android-ui", self.plan().stdout)

    def test_changed_ui_requires_clean_commit_and_reports_missing_fixture(self):
        self.trace_tools()
        self.write("ui-compose/src/main/ParkingScreen.kt")
        result = self.gate()
        self.assertEqual(3, result.returncode, result.stderr)
        self.assertIn("DEFER android-ui", result.stderr)
        self.commit()
        self.assertIn("RUN android-ui", self.plan().stdout)
        result = self.gate()
        self.assertNotEqual(0, result.returncode, result.stderr)
        self.assertIn("PREFLIGHT_MANIFEST", result.stderr)

    def test_changed_ui_calls_runner_and_propagates_its_failure(self):
        self.trace_tools()
        self.write("build-support/preflight.py",
                   "import sys\nfrom pathlib import Path\n"
                   "Path('.git/runner').write_text(repr(sys.argv[1:]))\nraise SystemExit(2)\n")
        self.write("app/src/androidTestPreflight/Run4UiTest.kt")
        head = self.commit()
        result = self.gate(PREFLIGHT_MANIFEST="fixture directory/fixture.json")
        self.assertEqual(2, result.returncode, result.stderr)
        self.assertEqual(repr(["local-ui", "--manifest", "fixture directory/fixture.json", "--source-commit", head]),
                         (self.root / ".git/runner").read_text())

    def test_isolated_benches_product_and_special_inputs(self):
        cases = {
            "docs/test-plan.md": set(),
            "docs/design/v1/tokens.md": {"python", "product"},
            "docs/design/v1/tokens.json": {"python", "product"},
            "docs/architecture/ui-contract-spec.md": {"python", "product"},
            "docs/plans/g4-2-windows-plan.md": FULL,
            "research-tools/sdr-bench-windows/cycle.c": FULL | {"winusb"},
            "research-tools/sdr-bench-windows/check.sh": FULL | {"winusb"},
            ".github/workflows/sdr6-winusb.yml": FULL | {"winusb"},
            "docs/research/command-catalog.md": FULL | {"winusb"},
            "app/src/main/jni/sdr6.c": {"python", "product"},
            "app/src/gpsCheck/AndroidManifest.xml": {"python", "product"},
            "ui-compose/src/test/resources/screenshots/test.png": {"python", "product"},
            "third_party/rtl/fm.c": {"python", "product"},
            "tests/build_version/test_version_name.py": FULL,
        }
        for module in BENCHES:
            cases[f"research-tools/{module}/src/name with spaces.kt"] = {"python", module}
        for path, groups in cases.items():
            with self.subTest(path=path):
                file = self.write(path)
                try:
                    self.assertPlan(groups)
                finally:
                    file.unlink()

    def test_local_branch_index_worktree_and_new_files_are_unioned(self):
        self.write("app/src/new.kt")
        self.write("research-tools/sdr-hu/src/existing.kt")
        self.commit()
        self.write("research-tools/motion-hu/src/one.kt")
        self.git("add", ".")
        self.write("research-tools/sdr-hu/src/existing.kt", "edited")
        self.write("research-tools/sdr-bench/src/tab\tand\nnewline.kt")
        self.assertPlan({"python", "product", *BENCHES})

    def test_rename_checks_both_sides_and_deleting_a_module_keeps_no_dangling_task(self):
        file = self.write("research-tools/sdr-hu/src/file.kt")
        self.git("update-ref", "refs/remotes/origin/main", self.commit())
        target = self.root / "research-tools/motion-hu/src/new.kt"
        target.parent.mkdir()
        file.rename(target)
        self.git("add", ".")
        self.assertPlan({"python", "sdr-hu", "motion-hu"})
        target.unlink()
        self.git("add", ".")
        self.assertPlan({"python", "sdr-hu"})
        shutil.rmtree(self.root / "research-tools/sdr-hu")
        self.assertPlan(FULL - {"sdr-hu"})

    def test_empty_unknown_and_shared_inputs_require_full_validation(self):
        self.assertPlan(FULL)
        for path in ("unknown.md", "docs/new/unknown.md", "research-tools/motion-hu/build.gradle.kts",
                     "settings.gradle.kts", "gradle/libs.versions.toml", ".github/workflows/ci.yml",
                     "build-support/version_name.py", "ui-contract/src/testFixtures/x.kt",
                     "research-tools/sdr6-winusb-cycle/fm.c"):
            with self.subTest(path=path):
                file = self.write(path, "modified")
                self.assertPlan(FULL)
                if path.endswith("build.gradle.kts"):
                    file.write_text("fixture")
                else:
                    file.unlink()
        self.write("build-support/validate.sh", (SUPPORT / "validate.sh").read_text() + "\n")
        self.assertPlan(FULL)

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
        self.assertIn("fallback", self.assertPlan(FULL, missing_base=True))
        self.assertPlan(FULL, "push", "0" * 40, self.base, missing_base=True)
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

    def gate(self, mode="changed", **env):
        return subprocess.run(["bash", "build-support/validate.sh", mode], cwd=self.root,
                              env=dict(self.env, **env), text=True, capture_output=True)

    def test_changed_docs_checks_links_and_skips_unrelated_programs(self):
        report = self.write("docs/acceptance/report.md", "[plan](../test-plan.md)\n")
        self.write("docs/test-plan.md", "See [details](acceptance/report.md#details)\n")
        result = self.gate()
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn("docs", result.stdout)
        self.assertFalse((self.root / "invoked").exists())
        report.write_text("[missing](../missing.md)\n")
        result = self.gate()
        self.assertNotEqual(0, result.returncode)
        self.assertIn("missing.md", result.stderr)
        self.assertFalse((self.root / "invoked").exists())

    def test_changed_mixed_diff_runs_both_python_suites_and_propagates_gradle_failure(self):
        self.fixture_suites()
        self.git("update-ref", "refs/remotes/origin/main", self.commit())
        self.write("docs/acceptance/change.md")
        self.write("app/src/new.kt")
        result = self.gate()
        self.assertEqual(55, result.returncode, result.stderr)
        for marker in (".git/research", ".git/build_version", "invoked"):
            self.assertTrue((self.root / marker).exists())

    def ci(self, event, base, head):
        output = self.root / ".git/output"
        output.unlink(missing_ok=True)
        result = self.gate("ci", GITHUB_EVENT_NAME=event, PLAN_BASE=base, PLAN_HEAD=head,
                           GITHUB_OUTPUT=str(output))
        if result.returncode:
            self.assertFalse(output.exists())
            return result.returncode
        return output.read_text().strip()

    def test_ci_only_skips_suites_for_verified_documentation(self):
        self.write("docs/acceptance/guide.md", "[report](report.md)\n")
        docs = self.commit()
        self.assertEqual("mode=docs", self.ci("push", self.base, docs))
        self.assertEqual("mode=docs", self.ci("pull_request", self.base, docs))
        self.assertEqual("mode=full", self.ci("push", docs, docs))
        self.assertEqual("mode=full", self.ci("push", "0" * 40, docs))
        self.write("docs/design/v1/tokens.md")
        head = self.commit()
        self.assertEqual("mode=product", self.ci("push", docs, head))
        self.assertNotEqual("mode=docs", self.ci("push", self.base, docs))
        for path in ("docs/plans/g4-2-windows-plan.md", "research-tools/motion-hu/src/file.kt",
                     "docs/research/command-catalog.md", "docs/new/unknown.md", "app/src/other.kt"):
            self.write(path)
            previous, head = head, self.commit()
            expected = {"research-tools/motion-hu/src/file.kt": "motion-hu", "app/src/other.kt": "product"}
            self.assertEqual("mode=" + expected.get(path, "full"), self.ci("push", previous, head), path)
        self.write("docs/acceptance/appendix.md")
        tip = self.commit()
        self.assertEqual("mode=full", self.ci("pull_request", docs, tip))
        self.assertEqual("mode=full", self.ci("push", docs, tip))
        self.write("build-support/validation_selection.py", "raise SystemExit(42)")
        self.assertEqual(42, self.ci("push", head, tip))
        self.write("build-support/validation_selection.py", "print('')")
        self.assertNotEqual("mode=docs", self.ci("push", head, tip))

    def test_ci_merge_validates_the_pr_diff_without_unrelated_base_changes(self):
        self.write("docs/acceptance/other.md")
        head = self.commit()
        self.git("checkout", "-q", "--detach", self.base)
        self.write("app/src/new.kt")
        base_tip = self.commit()
        self.git("merge", "-qm", "merge fixture", head)
        self.assertEqual("mode=docs", self.ci("pull_request", base_tip, head))
        self.assertNotEqual("mode=docs", self.ci("pull_request", self.base, head))

    def test_docs_rejects_bad_diff_and_checks_incoming_links_after_rename(self):
        report = self.write("docs/acceptance/report.md", "trailing space \n")
        self.assertNotEqual(0, self.gate().returncode)
        report.write_text("updated\n")
        link = self.write("docs/test-plan.md", "[report](acceptance/report.md)\n")
        self.git("update-ref", "refs/remotes/origin/main", self.commit())
        report.rename(report.with_name("new name.md"))
        self.assertNotEqual(0, self.gate().returncode)
        link.write_text("[report](acceptance/new%20name.md)\n")
        self.assertEqual(0, self.gate().returncode)

    def test_docs_extension_alone_does_not_admit_symlinks_or_binary_files(self):
        path = self.root / "docs/acceptance/report.md"
        path.unlink()
        path.symlink_to("../../gradlew")
        self.assertPlan(FULL)
        self.assertEqual("mode=full", self.ci("push", self.base, self.commit()))
        path.unlink()
        path.write_bytes(b"not\0markdown")
        self.assertEqual("mode=full", self.ci("push", self.base, self.commit()))

    def test_untracked_whitespace_is_not_silently_accepted(self):
        self.write("docs/acceptance/untracked.md", "trailing \n")
        self.assertNotEqual(0, self.gate().returncode)

    def test_unexpected_changes_in_merge_checkout_require_full_gate(self):
        self.write("docs/acceptance/other.md")
        head = self.commit()
        self.git("checkout", "-q", "--detach", self.base)
        self.write("docs/test-plan.md")
        base_tip = self.commit()
        self.git("merge", "-q", "--no-commit", "--no-ff", head)
        self.write("app/src/new.kt")
        self.commit()
        self.assertEqual("mode=full", self.ci("pull_request", base_tip, head))

    def test_examples_are_not_links_but_adjacent_prose_is_checked(self):
        example = ("      ```powershell\n      [bool](Get-Process)\n      ```\n"
                   "~~~\n[byte[]](0x01, 0x02)\n~~~\n")
        guide = self.write("docs/plans/guide.md", example + "[report](../acceptance/report.md)\n")
        result = self.gate()
        self.assertEqual(0, result.returncode, result.stderr)
        guide.write_text(example + "[missing](bad.md)\n")
        self.assertIn("bad.md", self.gate().stderr)

    def test_deleted_or_replaced_non_document_requires_full_gate(self):
        path = self.root / "docs/acceptance/report.md"
        path.unlink()
        path.symlink_to("../../gradlew")
        symlink = self.commit()
        path.unlink()
        self.assertEqual("mode=full", self.ci("push", symlink, self.commit()))
        path.write_bytes(b"binary\0")
        binary = self.commit()
        path.write_text("text")
        self.assertEqual("mode=full", self.ci("pull_request", binary, self.commit()))

    def test_executable_in_index_cannot_hide_behind_plain_worktree_text(self):
        self.git("update-index", "--chmod=+x", "docs/acceptance/report.md")
        self.assertPlan(FULL)

    def fixture_suites(self):
        for suite in ("research", "build_version"):
            self.write(f"tests/{suite}/test_fixture.py",
                       "import unittest\nfrom pathlib import Path\nclass Fixture(unittest.TestCase):\n"
                       f'    def test_run(self): Path(".git/{suite}").touch()\n')

    def trace_tools(self):
        self.write(".gitignore", "__pycache__/\nbuild/\n")
        self.fixture_suites()
        self.write("gradlew", """#!/bin/sh
echo "$*" >> .git/gradle
if [ "$1" != -p ]; then
    for variant in debug preflight; do
        directory=app/build/outputs/apk/$variant
        mkdir -p "$directory"
        echo fixture > "$directory/app-$variant.apk"
    done
    exit "${ROOT_EXIT:-0}"
fi
""").chmod(0o755)
        self.git("update-ref", "refs/remotes/origin/main", self.commit())

    def test_every_standalone_bench_runs_only_its_checks(self):
        self.trace_tools()
        for module in BENCHES:
            with self.subTest(module=module):
                file = self.write(f"research-tools/{module}/src/main/Test.kt")
                result = self.gate()
                self.assertEqual(0, result.returncode, result.stderr)
                trace = self.root / ".git/gradle"
                self.assertEqual([f":{module}:testDebugUnitTest :{module}:lintDebug :{module}:assembleDebug"],
                                 trace.read_text().splitlines())
                self.assertNotIn("app-debug.apk", result.stdout)
                for suite in ("research", "build_version"):
                    marker = self.root / ".git" / suite
                    self.assertTrue(marker.exists())
                    marker.unlink()
                trace.unlink()
                file.unlink()

    def test_product_keeps_both_ui_boundaries_all_product_tasks_and_hashes(self):
        self.trace_tools()
        self.write("ui-contract/src/main/Radio.kt")
        result = self.gate()
        self.assertEqual(3, result.returncode, result.stderr)
        consumer, standalone, root = (self.root / ".git/gradle").read_text().splitlines()
        self.assertEqual("-p build-support/ui-contract-consumer check", consumer)
        self.assertEqual("-p build-support/ui-compose-standalone :ui-compose:assembleDebug "
                         ":ui-sandbox:checkSandboxIsolation", standalone)
        expected = [":ui-contract:test", ":app:assemblePreflight"]
        for module in ("app", "ui-compose", "ui-sandbox"):
            expected.extend([f":{module}:test", f":{module}:lint", f":{module}:assembleDebug"])
        self.assertCountEqual(expected, root.split())
        for variant in ("debug", "preflight"):
            self.assertIn(f"app-{variant}.apk", result.stdout)

    def test_mixed_selection_is_the_same_locally_and_in_ci_and_propagates_failure(self):
        self.trace_tools()
        self.write("research-tools/sdr-hu/src/test/Inventory.kt")
        self.write("research-tools/motion-hu/src/main/Speed.kt")
        self.write("app/src/main/Receiver.kt")
        self.write("docs/test-plan.md")
        head = self.commit()
        base = self.git("rev-parse", "origin/main")
        for event in ("pull_request", "push"):
            mode = self.ci(event, base, head)
            self.assertEqual("mode=product motion-hu sdr-hu", mode)
        result = self.gate(ROOT_EXIT="48")
        self.assertEqual(48, result.returncode, result.stderr)
        trace = self.root / ".git/gradle"
        local = trace.read_text()
        self.assertIn(":app:assemblePreflight", local)
        self.assertIn(":motion-hu:lintDebug", local)
        self.assertIn(":sdr-hu:testDebugUnitTest", local)
        self.assertNotIn(":sdr-bench:", local)
        self.assertNotIn("app-debug.apk", result.stdout)
        trace.unlink()
        ci = self.gate("ci-android", ANDROID_GATE=mode.removeprefix("mode="))
        self.assertEqual(0, ci.returncode, ci.stderr)
        self.assertEqual(local, trace.read_text())

    def test_common_and_unknown_changes_keep_full_gate_without_explicit_deleted_tasks(self):
        self.trace_tools()
        self.write("research-tools/sdr-hu/src/main/File.kt")
        for path in ("settings.gradle.kts", "build-support/version_name.py", "gradle/libs.versions.toml",
                     "ui-contract/src/testFixtures/Test.kt", "docs/new/unknown.md", ".github/workflows/ci.yml"):
            with self.subTest(path=path):
                file = self.write(path)
                self.assertEqual(3, self.gate().returncode)
                trace = self.root / ".git/gradle"
                self.assertEqual("test lint assembleDebug assemblePreflight", trace.read_text().splitlines()[-1])
                trace.unlink()
                file.unlink()
        shutil.rmtree(self.root / "research-tools/sdr-hu")
        self.assertEqual(3, self.gate().returncode)
        self.assertNotIn(":sdr-hu:", trace.read_text())

    def test_unknown_ci_dispatch_does_not_run_gradle(self):
        for invalid in ("", "docs", "sdr-hu --offline", "product\nfull", "unregistered"):
            self.assertNotEqual(0, self.gate("ci-android", ANDROID_GATE=invalid).returncode)
        self.assertFalse((self.root / "invoked").exists())

    def test_mixed_non_text_document_does_not_narrow_the_full_gate(self):
        self.write("app/src/new.kt")
        self.write("docs/test-plan.md", "binary\0")
        self.assertPlan(FULL)

    def test_build_scripts_inside_sources_keep_the_full_gate(self):
        for path in ("app/src/main/jni/Android.mk", "app/src/main/jni/Application.mk",
                     "app/src/test/jni/test.sh", "research-tools/sdr-bench/src/main/jni/Android.mk"):
            with self.subTest(path=path):
                file = self.write(path)
                self.assertPlan(FULL)
                file.unlink()

    def test_documentation_checks_are_kept_alongside_android_selection(self):
        self.write("research-tools/sdr-hu/src/main/File.kt")
        self.write("docs/test-plan.md", "[bad](missing.md)\n")
        head = self.commit()
        self.assertIn("missing.md", self.gate().stderr)
        self.assertIsInstance(self.ci("push", self.base, head), int)
        self.write("docs/test-plan.md", "[report](acceptance/report.md)\n")
        self.assertEqual("mode=sdr-hu", self.ci("push", self.base, self.commit()))
