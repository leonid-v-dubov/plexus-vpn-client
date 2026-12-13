#!/usr/bin/env python3
"""Fail if a Gradle dependency report contains known telemetry/analytics SDKs."""
import re
import sys
from pathlib import Path

if len(sys.argv) != 2:
    print("usage: check_zero_telemetry.py <dependency-report>", file=sys.stderr)
    sys.exit(2)
report = Path(sys.argv[1])
if not report.exists():
    print(f"dependency report not found: {report}", file=sys.stderr)
    sys.exit(2)
text = report.read_text(encoding="utf-8", errors="replace")
patterns = {
    "firebase-analytics": r"com\.google\.firebase:firebase-(analytics|crashlytics|perf|messaging)",
    "google-analytics": r"com\.google\.android\.gms:play-services-(analytics|ads|measurement)",
    "sentry": r"io\.sentry:",
    "datadog": r"com\.datadog:",
    "mixpanel": r"com\.mixpanel\.android:",
    "amplitude": r"com\.amplitude:",
    "bugsnag": r"com\.bugsnag:",
    "appcenter": r"com\.microsoft\.appcenter:",
    "segment": r"com\.segment\.analytics",
    "adjust": r"com\.adjust\.sdk:",
    "appsflyer": r"com\.appsflyer:",
}
hits = []
for name, pattern in patterns.items():
    for line_no, line in enumerate(text.splitlines(), 1):
        if re.search(pattern, line, re.IGNORECASE):
            hits.append((name, line_no, line.strip()))
if hits:
    for name, line_no, line in hits:
        print(f"telemetry dependency blocked: {name} at {report}:{line_no}: {line}", file=sys.stderr)
    sys.exit(1)
print("zero-telemetry dependency scan: no analytics, crash-reporting, or tracking SDKs found")
