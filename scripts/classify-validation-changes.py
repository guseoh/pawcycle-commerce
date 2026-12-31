#!/usr/bin/env python3
"""Classify changed paths into Repository Validation component groups."""

from __future__ import annotations

import argparse
import re
import sys
from pathlib import PurePosixPath

GROUPS = ("harness", "backend", "frontend", "production")
ALL_COMPONENT_FILES = {
    "scripts/classify-validation-changes.py",
    "scripts/classify-production-image-changes.py",
    "scripts/test_release_workflows.py",
    "scripts/test_validate_conventions_workflow.py",
}
HARNESS_FILES = {
    "AGENTS.md",
    ".coderabbit.yaml",
    ".github/pull_request_template.md",
    "CONTRIBUTING.md",
    "scripts/validate-task-artifacts.py",
    "scripts/test_validate_task_artifacts.py",
    "docs/runbook/lean-harness.md",
    "docs/reports/README.md",
    "docs/reports/task-report-template.md",
}
ROLE_COMPONENTS = {
    "backend-engineer": ("harness",),
    "frontend-engineer": ("harness",),
    "platform-sre": ("harness",),
    "product-planner": ("harness",),
    "ux-designer": ("harness",),
    "qa-engineer": ("harness",),
    "tech-lead": ("harness",),
}

SUPPORT_SKILLS = {
    "codex-delta-prompt", "ci-failure-triage", "pr-readiness-review",
    "github-mcp-readonly", "ui-ux-pro-max",
}


def is_skill_document(path: str) -> bool:
    parts = PurePosixPath(path).parts
    return (
        len(parts) >= 4
        and parts[:2] == (".agents", "skills")
        and parts[2] in ROLE_COMPONENTS.keys() | SUPPORT_SKILLS
        and PurePosixPath(path).suffix == ".md"
        and (
            parts[3:] == ("SKILL.md",)
            or (parts[2] == "ui-ux-pro-max" and parts[3:] == ("PAWCYCLE.md",))
            or (parts[3] == "references" and len(parts) >= 5
                and not {"data", "scripts"}.intersection(parts[4:-1]))
        )
    )


def normalized(path: str) -> str:
    value = PurePosixPath(path.strip().replace("\\", "/")).as_posix()
    return value[2:] if value.startswith("./") else value


def role_components(path: str) -> tuple[str, ...] | None:
    for role, components in ROLE_COMPONENTS.items():
        if path == f"docs/roles/{role}.md":
            return components
    path_role = {
        "backend/AGENTS.md": "backend-engineer",
        "frontend/AGENTS.md": "frontend-engineer",
        "infra/AGENTS.md": "platform-sre",
        "qa/AGENTS.md": "qa-engineer",
    }.get(path)
    return ROLE_COMPONENTS.get(path_role) if path_role else None


def is_backend_http_contract(path: str) -> bool:
    """Return whether a backend path can change the frontend-visible HTTP contract."""
    source_prefix = "backend/src/main/java/com/pawcycle/backend/"
    if not path.startswith(source_prefix):
        return False
    if "/performance/" in path or "/internal/" in path:
        return False
    if "/api/" in path:
        return True
    if "/common/error/" in path or path.endswith("/common/security/ApiErrorWriter.java"):
        return True
    filename = PurePosixPath(path).name
    if filename.endswith("Controller.java") or filename.endswith("ExceptionHandler.java"):
        return True
    # Catalog controllers expose application DTOs, including nested facets.
    if re.match(r"catalog/[^/]+/application/", path[len(source_prefix):]):
        return filename.endswith(("Request.java", "Response.java"))
    return bool(re.search(r"/(?:commerce|subscription)/[^/]*(?:Request|Response)\.java$", path))


def classify(paths: list[str]) -> dict[str, bool]:
    result = {group: False for group in GROUPS}
    unknown: list[str] = []
    for raw_path in paths:
        path = normalized(raw_path)
        if not path or path == ".":
            continue
        if path in ALL_COMPONENT_FILES or path.startswith(".github/workflows/"):
            return {group: True for group in GROUPS}
        components = role_components(path)
        if components:
            for component in components:
                result[component] = True
        elif is_skill_document(path):
            result["harness"] = True
        elif path.startswith(("qa/", "infra/performance/")):
            if PurePosixPath(path).suffix == ".md":
                result["harness"] = True
            else:
                # Workloads, executable fixtures, instrumentation and new formats
                # retain all gates; dedicated contract workflows remain additive.
                return {group: True for group in GROUPS}
        elif path.startswith("infra/local-integration/"):
            return {group: True for group in GROUPS}
        elif path in {"infra/production/" + role + suffix
                      for role in ("backend", "frontend")
                      for suffix in (".Dockerfile", ".Dockerfile.dockerignore")}:
            result["production"] = True
            result["backend" if "/backend." in path else "frontend"] = True
        elif is_backend_http_contract(path):
            result["backend"] = True
            result["frontend"] = True
        elif path.startswith("backend/"):
            result["backend"] = True
        elif path.startswith("frontend/"):
            result["frontend"] = True
        elif path.startswith("infra/production/") or path.startswith("infra/production-observability/") or path.startswith("infra/production-metrics-proxy/") or path.startswith("infra/production-session-redis/"):
            result["production"] = True
        elif (
            path in HARNESS_FILES
            or path.startswith(".githooks/")
            or path.startswith("docs/")
            or path.startswith("scripts/")
            or path.startswith(".github/scripts/")
            or path.startswith(".github/fixtures/")
        ):
            result["harness"] = True
        else:
            unknown.append(path)
    if unknown:
        print(f"미분류 변경 경로: {', '.join(unknown)}", file=sys.stderr)
        return {group: True for group in GROUPS}
    return result


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("paths", nargs="*")
    return parser.parse_args()


def main() -> int:
    args = parse_args()
    paths = args.paths or sys.stdin.read().splitlines()
    for group, enabled in classify(paths).items():
        print(f"{group}={'true' if enabled else 'false'}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
