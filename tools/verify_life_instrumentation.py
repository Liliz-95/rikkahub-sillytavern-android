"""Require actual on-device cases for every committed life persistence test, not just a green task."""
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as ET

repo = Path(__file__).resolve().parents[1]
report_dir = Path(sys.argv[1]) if len(sys.argv) > 1 else repo / "life/build/outputs/androidTest-results"
expected = set()
for root in (repo / "life/src/androidTest/java", repo / "ui/src/androidTest/java"):
    for source in root.rglob("*Test.kt"):
        content = source.read_text(encoding="utf-8")
        package = re.search(r"package\s+([\w.]+)", content).group(1)
        expected.update((package + "." + source.stem, method)
                        for method in re.findall(r"@Test\s+fun\s+(\w+)\s*\(", content))
observed = {}
for report in report_dir.rglob("*.xml"):
    for case in ET.parse(report).getroot().iter("testcase"):
        key = (case.get("classname"), case.get("name"))
        status = "failed" if any(case.find(tag) is not None for tag in ("failure", "error", "skipped")) else "passed"
        if observed.get(key) != "failed":
            observed[key] = status
missing = expected - observed.keys()
failed = {key for key, value in observed.items() if value != "passed"}
if not expected or not observed or missing or failed:
    raise SystemExit(f"Instrumented verification rejected: expected={len(expected)}, observed={len(observed)}, "
                     f"missing={sorted(missing)}, failed={sorted(failed)}")
print(f"Verified {len(expected)} actual instrumented cases; no missing, failed or skipped tests.")
