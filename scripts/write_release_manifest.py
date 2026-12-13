#!/usr/bin/env python3
"""Write build-manifest.json for a CI release build.

Reads the reproduced engine hash/match verdict and the vkturn inclusion
verdict from the environment, hashes whatever APKs the gradle build
produced, and emits the manifest the publish flow inspects before anyone
signs or uploads an artifact."""
import glob
import hashlib
import json
import os
import sys

def main() -> int:
    apk_dir = "androidApp/build/outputs/apk/full/release"
    apks = sorted(glob.glob(os.path.join(apk_dir, "*.apk")))
    if not apks:
        print("no APKs found in " + apk_dir, file=sys.stderr)
        return 1
    entries = {}
    for path in apks:
        data = open(path, "rb").read()
        entries[os.path.basename(path)] = {
            "sha256": hashlib.sha256(data).hexdigest(),
            "sizeBytes": len(data),
        }
    manifest = {
        "engineAar": {
            "sha256": os.environ.get("ENGINE_AAR_SHA256", ""),
            "hashMatchesCommittedProvenance": os.environ.get("ENGINE_HASH_MATCH", ""),
            "provenance": (
                "rebuilt in CI from XTLS/libXray v26.11.9 + pristine "
                "xray-core v26.11.9 + in-repo TLS sniff patch"
            ),
        },
        "vkturnAar": os.environ.get("VKTURN_VERDICT", "absent"),
        "signing": "unsigned - sign locally with apksigner before publishing",
        "apks": entries,
    }
    with open("build-manifest.json", "w") as fh:
        json.dump(manifest, fh, indent=2)
    print(json.dumps(manifest, indent=2))
    return 0

if __name__ == "__main__":
    sys.exit(main())
