#!/usr/bin/env python3
"""Verify that consumed plexus-design artifacts are byte-identical copies."""
import hashlib
import json
import sys
from pathlib import Path

root = Path(__file__).resolve().parents[1]
design = root / "design"
manifest_path = design / "manifest.sha256.json"
if not manifest_path.exists():
    print("design drift check: missing design/manifest.sha256.json", file=sys.stderr)
    sys.exit(1)
expected = json.loads(manifest_path.read_text(encoding="utf-8"))
actual_files = {
    str(path.relative_to(design)).replace("\\", "/")
    for path in design.rglob("*")
    if path.is_file() and path.name != "manifest.sha256.json"
}
expected_files = set(expected)
missing = sorted(expected_files - actual_files)
extra = sorted(actual_files - expected_files)
changed = []
for rel in sorted(expected_files & actual_files):
    digest = hashlib.sha256((design / rel).read_bytes()).hexdigest()
    if digest != expected[rel]:
        changed.append(rel)
if missing or extra or changed:
    for rel in missing:
        print(f"missing: {rel}", file=sys.stderr)
    for rel in extra:
        print(f"untracked generated artifact: {rel}", file=sys.stderr)
    for rel in changed:
        print(f"digest mismatch: {rel}", file=sys.stderr)
    sys.exit(1)
print(f"design drift check: {len(expected_files)} generated artifacts match upstream digests")
