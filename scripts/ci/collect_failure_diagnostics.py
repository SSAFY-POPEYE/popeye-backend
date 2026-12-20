"""Export JUnit failure locations and cause types without response bodies or secrets."""
import json
from pathlib import Path
import re
import xml.etree.ElementTree as ET

output = Path("build/ci-diagnostics")
output.mkdir(parents=True, exist_ok=True)
frame = re.compile(r"^\s*at [\w.$/]+\((?:[\w$]+\.java:\d+|Native Method|Unknown Source)\)$")
cause = re.compile(r"^\s*(?:(?:Caused by|Suppressed):\s*)?((?:[A-Za-z_$][\w$]*\.)+[A-Za-z_$][\w$]*)(?::|$)")
method = re.compile(r"^([A-Za-z_$][\w$]*)\(")
signals = ("Connection closed prematurely", "Connection refused", "Command timed out", "Connection reset", "Broken pipe")
reports = []
for report in sorted(Path(".").glob("*-app/build/test-results/*/TEST-*.xml")):
    suite = ET.parse(report).getroot()
    failures = []
    for index, case in enumerate(suite.findall("testcase")):
        for failure in (*case.findall("failure"), *case.findall("error")):
            text = failure.text or ""
            name = method.match(case.get("name", ""))
            failures.append({
                "case_index": index,
                "method": name[1] if name else "parameterized-case",
                "exception_types": [match[1] for line in text.splitlines() if (match := cause.match(line))],
                "frames": [line.strip() for line in text.splitlines() if frame.fullmatch(line)],
                "transport_signals": [value for value in signals if value in text],
            })
    if failures:
        captured = "\n".join(suite.findtext(tag, "") for tag in ("system-out", "system-err"))
        events = []
        for line in captured.splitlines():
            if not re.match(r"^\d{4}-\d\d-\d\dT[\d:.+Z-]+ ", line):
                continue
            event = None
            if "ConnectionWatchdog" in line and "Cannot reconnect" in line:
                event = "cannot_reconnect"
            elif "ConnectionWatchdog" in line and "Reconnecting," in line:
                event = "reconnecting"
            elif "ReconnectionHandler" in line and "Reconnected to" in line:
                event = "reconnected"
            if event:
                events.append({"time": line.split(" ", 1)[0], "event": event})
        reports.append({"report": report.as_posix(), "suite": suite.get("name"), "failures": failures,
                        "transport_events": events,
                        "transport_signals": [value for value in signals if value in captured]})
result = {"format": 1, "messages_and_captured_output_omitted": True, "reports": reports}
(output / "junit-failures.json").write_text(json.dumps(result, ensure_ascii=True, indent=2), encoding="utf-8")
print(f"Collected {sum(len(r['failures']) for r in reports)} failures; exception messages and captured output omitted")
