#!/usr/bin/env python3
"""Compare upstream and fork Android Lint/JUnit XML without hiding original reports."""

import argparse
from collections import Counter
from pathlib import Path
import xml.etree.ElementTree as ET


def project_path(value: str) -> str:
    normalized = value.replace("\\", "/")
    for marker in ("/app/", "/plugins/", "/web/"):
        if marker in normalized:
            return marker.lstrip("/") + normalized.split(marker, 1)[1]
    return normalized


def lint_issues(report: Path) -> Counter[tuple[str, str, str, str]]:
    issues: Counter[tuple[str, str, str, str]] = Counter()
    for issue in ET.parse(report).getroot().iter("issue"):
        location = issue.find("location")
        path = project_path(location.get("file", "")) if location is not None else ""
        key = (
            issue.get("severity", ""),
            issue.get("id", ""),
            path,
            issue.get("message", ""),
        )
        issues[key] += 1
    return issues


def failed_tests(directory: Path) -> Counter[tuple[str, str]]:
    failures: Counter[tuple[str, str]] = Counter()
    for report in directory.rglob("TEST-*.xml"):
        for case in ET.parse(report).getroot().iter("testcase"):
            if case.find("failure") is not None or case.find("error") is not None:
                failures[(case.get("classname", ""), case.get("name", ""))] += 1
    return failures


def show_difference(label: str, upstream: Counter, current: Counter) -> int:
    added = current - upstream
    removed = upstream - current
    print(f"{label}: upstream={sum(upstream.values())}, current={sum(current.values())}, "
          f"added={sum(added.values())}, removed={sum(removed.values())}")
    for key, count in sorted(added.items()):
        print(f"  NEW x{count}: {key}")
    for key, count in sorted(removed.items()):
        print(f"  GONE x{count}: {key}")
    return sum(added.values())


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--upstream-lint", type=Path, required=True)
    parser.add_argument("--current-lint", type=Path, required=True)
    parser.add_argument("--upstream-tests", type=Path, required=True)
    parser.add_argument("--current-tests", type=Path, required=True)
    parser.add_argument("--fail-on-new-errors", action="store_true")
    args = parser.parse_args()
    upstream_lint = lint_issues(args.upstream_lint)
    current_lint = lint_issues(args.current_lint)
    new_errors = show_difference(
        "Lint errors",
        Counter({k: n for k, n in upstream_lint.items() if k[0] == "Error"}),
        Counter({k: n for k, n in current_lint.items() if k[0] == "Error"}),
    )
    show_difference(
        "Lint non-errors",
        Counter({k: n for k, n in upstream_lint.items() if k[0] != "Error"}),
        Counter({k: n for k, n in current_lint.items() if k[0] != "Error"}),
    )
    new_tests = show_difference(
        "Failed tests", failed_tests(args.upstream_tests), failed_tests(args.current_tests)
    )
    return int(args.fail_on_new_errors and (new_errors > 0 or new_tests > 0))


if __name__ == "__main__":
    raise SystemExit(main())
