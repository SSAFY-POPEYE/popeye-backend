"""Publish Gradle's JUnit results in the Actions log and job summary."""

from collections import Counter
import os
import sys
from pathlib import Path
import xml.etree.ElementTree as ET


test_task = sys.argv[1] if len(sys.argv) > 1 else "test"
reports = sorted(Path(".").glob(f"*-app/build/test-results/{test_task}/TEST-*.xml"))
results = []
for report in reports:
    for case in ET.parse(report).iter("testcase"):
        outcome = "PASS"
        if case.find("failure") is not None or case.find("error") is not None:
            outcome = "FAIL"
        elif case.find("skipped") is not None:
            outcome = "SKIP"
        results.append((outcome, case.attrib["classname"], case.attrib["name"]))

counts = Counter(outcome for outcome, _, _ in results)
lines = [
    "## Gradle 테스트 결과",
    "",
    f"전체 {len(results)}개 · 통과 {counts['PASS']}개 · 실패 {counts['FAIL']}개 · 건너뜀 {counts['SKIP']}개",
    "",
    *(f"- **{outcome}** {class_name} · {test_name}" for outcome, class_name, test_name in results),
]
if not results:
    lines.append("실행된 JUnit 테스트 결과를 찾을 수 없습니다.")

summary = "\n".join(lines) + "\n"
print(summary, end="")
if "GITHUB_STEP_SUMMARY" in os.environ:
    with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as stream:
        stream.write(summary)

if not results or counts["FAIL"]:
    raise SystemExit(1)
