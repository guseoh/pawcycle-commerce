#!/usr/bin/env python3
"""Static regressions for Production image publishing and deployment decommissioning."""

from pathlib import Path
import importlib.util
import re
import subprocess
import sys
import unittest

ROOT = Path(__file__).resolve().parents[1]
WORKFLOWS_DIR = ROOT / ".github" / "workflows"
PUBLISH_WORKFLOW = WORKFLOWS_DIR / "publish-production-images.yml"
PATH_CLASSIFIER = ROOT / "scripts" / "classify-production-image-changes.py"
SPEC = importlib.util.spec_from_file_location("production_image_classifier", PATH_CLASSIFIER)
if SPEC is None or SPEC.loader is None:
    raise RuntimeError("Production image classifier is unavailable")
CLASSIFIER = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(CLASSIFIER)
PRODUCTION_DEPLOY_WORKFLOW = WORKFLOWS_DIR / "production-deploy.yml"
AUTO_DISPATCH_PATTERNS = (
    re.compile(r"\bgh\s+workflow\s+run\s+[\"']?production-deploy\.yml\b"),
    re.compile(r"/actions/workflows/production-deploy\.yml/dispatches\b"),
    re.compile(r"createWorkflowDispatch[\s\S]{0,800}workflow_id\s*:\s*[\"']production-deploy\.yml[\"']"),
    re.compile(r"workflow_id\s*:\s*[\"']production-deploy\.yml[\"'][\s\S]{0,800}createWorkflowDispatch"),
)
AWS_WORKFLOW_PATTERNS = (
    "aws-actions/configure-aws-credentials",
    "aws ssm ",
    "aws ec2 ",
    "aws rds ",
    "aws s3 ",
    "aws cloudwatch ",
    "aws sns ",
)


class ReleaseWorkflowContractTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls.publish = PUBLISH_WORKFLOW.read_text(encoding="utf-8")
        cls.workflows = {
            path.name: path.read_text(encoding="utf-8")
            for path in WORKFLOWS_DIR.glob("*.yml")
        }

    def test_publish_workflow_uses_job_level_runtime_diff_gate(self) -> None:
        header = self.publish.split("permissions:", 1)[0]
        self.assertNotIn("paths:", header)
        self.assertIn("name: Classify production image changes", self.publish)
        self.assertIn('git diff --no-renames --name-only "$BEFORE_SHA" "$HEAD_SHA"', self.publish)
        self.assertIn('python scripts/classify-production-image-changes.py --components >> "$GITHUB_OUTPUT"', self.publish)
        self.assertIn('if ! changed_paths="$(git diff', self.publish)
        self.assertIn('if [ "$EVENT_NAME" = "workflow_dispatch" ]', self.publish)
        self.assertIn('org.opencontainers.image.revision=', self.publish)
        self.assertIn('Backend digest:', self.publish)
        self.assertIn('Frontend digest:', self.publish)
        publish_block = self.publish[self.publish.index("\n  publish:\n") :]
        self.assertIn("needs: classify", publish_block)
        self.assertIn("if: needs.classify.outputs.publish == 'true'", publish_block)

    def test_production_images_publish_native_amd64_and_arm64(self) -> None:
        # QEMU must be available before the Buildx builder is initialized.
        qemu = "docker/setup-qemu-action@99012661954931238ded8c8b007157a8430204e1"
        buildx = "docker/setup-buildx-action@e468171a9de216ec08956ac3ada2f0791b6bd435"
        self.assertEqual(1, self.publish.count(qemu))
        self.assertLess(self.publish.index(qemu), self.publish.index(buildx))
        self.assertEqual(2, self.publish.count("platforms: linux/amd64,linux/arm64"))
        self.assertEqual(2, self.publish.count("org.opencontainers.image.source=https://github.com/${{ github.repository }}"))
        self.assertEqual(2, self.publish.count("org.opencontainers.image.revision=${{ github.sha }}"))
        self.assertEqual(2, self.publish.count("provenance: false"))
        self.assertEqual(2, self.publish.count("sbom: false"))
        self.assertIn("if: github.ref == 'refs/heads/main'", self.publish)
        self.assertIn("if: needs.classify.outputs.publish == 'true'", self.publish)
        self.assertNotIn("production-deploy.yml", self.publish)
        for role in ("Backend", "Frontend"):
            block = self.publish.split(f"      - name: Build and push {role} image", 1)[1]
            block = block.split("      - name:", 1)[0]
            self.assertIn("platforms: linux/amd64,linux/arm64", block)
            self.assertIn("push: true", block)
            self.assertIn("org.opencontainers.image.source=", block)
            self.assertIn("org.opencontainers.image.revision=", block)

    def test_diff_guard_and_manual_publish_fail_safe(self) -> None:
        self.assertIn('''if [ "$EVENT_NAME" = "workflow_dispatch" ]; then''', self.publish)
        self.assertIn('''''|0000000000000000000000000000000000000000)''', self.publish)
        self.assertIn('''if [[ ! "$BEFORE_SHA" =~ ^[0-9a-f]{40}$ ]]''', self.publish)
        self.assertIn('''if ! changed_paths="$(git diff''', self.publish)
        self.assertIn("publish=true\\nbackend=true\\nfrontend=true", self.publish)

    def test_release_readiness_keeps_exact_sha_image_pair(self) -> None:
        readiness = (WORKFLOWS_DIR / "production-release-readiness.yml").read_text(
            encoding="utf-8"
        )
        self.assertIn('''-backend:${TARGET_SHA}''', readiness)
        self.assertIn('''-frontend:${TARGET_SHA}''', readiness)
        self.assertIn('''git merge-base --is-ancestor "$TARGET_SHA" HEAD''', readiness)
        self.assertIn('"refs/heads/main"', readiness)
        self.assertIn('^[0-9a-f]{40}$', readiness)
        self.assertIn('git cat-file -e "${TARGET_SHA}^{commit}"', readiness)
        self.assertEqual(readiness.count("docker buildx imagetools inspect"), 2)

    def test_current_target_does_not_imply_delivery_or_verification(self) -> None:
        spec = importlib.util.spec_from_file_location(
            "production_contracts", ROOT / "infra/production/validate-production-contracts.py"
        )
        module = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(module)
        readiness = self.workflows["production-release-readiness.yml"]
        architecture = module.ARCHITECTURE.read_text(encoding="utf-8")
        module.validate_current_status_contract(readiness, architecture)
        mutations = (
            (readiness, architecture.replace("**OCI app01**", "**없음**")),
            (readiness, architecture.replace("CD: **DEFER**", "CD: **ACTIVE**")),
            (readiness, architecture.replace("무중단 배포: **DEFER**", "무중단 배포: **ACTIVE**")),
            (readiness, architecture.replace("Production Verified가 아니다", "Production Verified")),
            (readiness.replace("Production activation remains OFF", "Production activation ACTIVE"), architecture),
            (readiness.replace("full CI success, deployment approval, or deployment success", "deployment success"), architecture),
            (readiness.replace("separate approval and recovery gates", "no approval"), architecture),
            (readiness + "There is no active Production deployment target.", architecture),
        )
        for index, (changed_readiness, changed_architecture) in enumerate(mutations):
            with self.subTest(mutation=index):
                with self.assertRaises(SystemExit):
                    module.validate_current_status_contract(changed_readiness, changed_architecture)


    def test_production_deploy_workflow_is_retired(self) -> None:
        self.assertFalse(PRODUCTION_DEPLOY_WORKFLOW.exists())

    def test_unapproved_ci_cannot_activate_host_cd(self) -> None:
        validation = self.workflows["validate-conventions.yml"]
        self.assertIn("infra/production/test-oci-release.py", validation)
        self.assertIn("infra/production/test-oci-cd.py", validation)
        self.assertIn("branches: [main]", validation)
        self.assertIn("github.event_name == 'pull_request'", validation)
        self.assertIn("python scripts/classify-validation-changes.py", validation)
        self.assertNotIn("grep -q 'publish=true'", validation)
        for name, workflow in self.workflows.items():
            with self.subTest(workflow=name):
                self.assertNotRegex(workflow, r"python(?:3)?\s+infra/production/oci-release\.py\b")
                self.assertNotRegex(workflow, r"python(?:3)?\s+infra/production/oci-cd\.py\b")
        import json
        policy = json.loads((ROOT / "infra/production/oci-cd-policy.example.json").read_text())
        self.assertFalse(policy["enabled"])
        self.assertIsNone(policy["approval_evidence"])

    def test_no_workflow_dispatches_retired_production_deploy(self) -> None:
        for workflow_name, workflow in self.workflows.items():
            for pattern in AUTO_DISPATCH_PATTERNS:
                with self.subTest(workflow=workflow_name, pattern=pattern.pattern):
                    self.assertIsNone(pattern.search(workflow))

    def test_no_workflow_contains_active_aws_execution(self) -> None:
        for workflow_name, workflow in self.workflows.items():
            lowered = workflow.lower()
            for pattern in AWS_WORKFLOW_PATTERNS:
                with self.subTest(workflow=workflow_name, pattern=pattern):
                    self.assertNotIn(pattern, lowered)


class ImagePublishClassifierTest(unittest.TestCase):
    def test_frontend_only_omits_backend_but_shared_and_unknown_keep_pair(self) -> None:
        for paths, expected in (
            (["backend/src/main/java/App.java"], {"backend": True, "frontend": False}),
            (["backend/build.gradle"], {"backend": True, "frontend": False}),
            (["infra/production/backend.Dockerfile"], {"backend": True, "frontend": False}),
            (["infra/production/frontend.Dockerfile"], {"backend": False, "frontend": True}),
            (["frontend/src/app/globals.css"], {"backend": False, "frontend": True}),
            (["frontend/public/logo.svg"], {"backend": False, "frontend": True}),
            (["docs/note.md", "frontend/src/app/globals.css"], {"backend": False, "frontend": True}),
            (["frontend/src/app/globals.css", "backend/build.gradle"], {"backend": True, "frontend": True}),
            ([".dockerignore"], {"backend": True, "frontend": True}),
            (["unknown.config"], {"backend": True, "frontend": True}),
            (["docs/note.md"], {"backend": False, "frontend": False}),
        ):
            with self.subTest(paths=paths):
                self.assertEqual(expected, CLASSIFIER.image_components(paths))

    def test_application_scope_excludes_migration_config_and_unclassified_inputs(self) -> None:
        for path in ("backend/src/main/resources/db/migration/V99.sql", "backend/src/main/resources/application.yml",
                     "backend/src/main/java/data-repair/Fix.java", "infra/production/nginx.https.conf", "unknown.toml"):
            self.assertEqual([path], CLASSIFIER.application_blockers([path]))
        self.assertEqual([], CLASSIFIER.application_blockers([
            "backend/src/main/java/com/pawcycle/backend/commerce/OrderService.java",
            "frontend/src/components/app-header.tsx", "backend/build.gradle", "docs/note.md",
            "backend/src/test/resources/fixtures.sql", "docs/query.sql", "scripts/backfill.sql"]))

    def test_build_deploy_and_policy_risk_are_separate(self) -> None:
        for path in ("infra/production/oci-release.py", "infra/production/oci-cd.py",
                     "infra/production/test-oci-cd.py", "infra/production/systemd/pawcycle-oci-cd.service"):
            self.assertEqual({"publish": False, "deploy": False, "risks": []}, CLASSIFIER.classify([path]))
        self.assertEqual({"publish": False, "deploy": True, "risks": ["runtime"]},
                         CLASSIFIER.classify(["infra/production/compose.yaml"]))
        self.assertIn("unknown", CLASSIFIER.classify(["infra/production/new-config.yaml"])["risks"])
        self.assertIn("sensitive", CLASSIFIER.classify(["backend/src/main/resources/db/migration/V99.sql"])["risks"])
        self.assertIn("application", CLASSIFIER.classify(["frontend/src/app/page.tsx"])["risks"])

    def test_non_image_changes_skip_both_images(self) -> None:
        paths = [
            "backend/src/test/java/ExampleTest.java",
            "backend/AGENTS.md",
            "frontend/AGENTS.md",
            "frontend/README.md",
            "frontend/scripts/run-tests.mjs",
            "frontend/src/lib/commerce-api.test.mts",
            "docs/runbook/release.md",
            "scripts/test_release_workflows.py",
            ".agents/skills/platform-sre/SKILL.md",
            ".github/workflows/validate-conventions.yml",
            "infra/performance/k6/test.js",
        ]
        for path in paths:
            with self.subTest(path=path):
                self.assertFalse(CLASSIFIER.should_publish([path]))

    def test_a1_monitor_removal_never_publishes_or_deploys_images(self) -> None:
        paths = ["infra/oci-a1/pawcycle-a1.service",
                 "infra/oci-a1/provisioner.example.json",
                 "infra/oci-capacity-cron/worker.mjs",
                 "infra/oci-capacity-cron/wrangler.jsonc",
                 ".github/scripts/oci_a1_capacity_monitor.py",
                 ".github/workflows/oci-a1-capacity-watch.yml",
                 "docs/runbook/oci-a1-capacity-watch.md"]
        self.assertEqual({"publish": False, "deploy": False, "risks": []},
                         CLASSIFIER.classify(paths))
        self.assertEqual({"backend": False, "frontend": False},
                         CLASSIFIER.image_components(paths))

    def test_backend_and_frontend_image_inputs_require_pair(self) -> None:
        paths = [
            "backend/src/main/java/com/pawcycle/backend/Application.java",
            "backend/src/main/resources/application.yml",
            "backend/build.gradle",
            "backend/gradle/wrapper/gradle-wrapper.properties",
            "infra/production/backend.Dockerfile",
            "infra/production/frontend.Dockerfile",
            "frontend/src/app/page.tsx",
            "frontend/package.json",
            "frontend/next.config.ts",
            ".github/workflows/publish-production-images.yml",
            ".dockerignore",
            "unknown-build-input.config",
        ]
        for path in paths:
            with self.subTest(path=path):
                self.assertTrue(CLASSIFIER.should_publish([path]))

    def test_mixed_diff_unknown_and_empty_diff(self) -> None:
        self.assertTrue(CLASSIFIER.should_publish([
            "backend/src/test/java/ExampleTest.java", "backend/build.gradle"
        ]))
        self.assertTrue(CLASSIFIER.should_publish([
            "README.md", "unclassified/new-file.toml"
        ]))
        self.assertFalse(CLASSIFIER.should_publish([]))

    def test_cli_publishes_exact_boolean_output(self) -> None:
        for paths, expected in (
            (["backend/src/test/java/A.java", "README.md"], "publish=false"),
            (["backend/src/test/java/A.java", "frontend/src/app/page.tsx"], "publish=true"),
            (["unknown.config"], "publish=true"),
        ):
            with self.subTest(paths=paths):
                run = subprocess.run(
                    [sys.executable, str(PATH_CLASSIFIER)],
                    input="\n".join(paths) + "\n",
                    capture_output=True, text=True, check=True,
                )
                self.assertEqual(run.stdout.strip(), expected)


if __name__ == "__main__":
    unittest.main()
