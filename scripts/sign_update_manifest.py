#!/usr/bin/env python3
"""Build and sign the direct-distribution update manifest.

Computes sha256/sizeBytes for every artifact APK, assembles the manifest
document and signs its canonical content rendering with the owner's offline
ECDSA P-256 update-signing key. The private key never leaves local key
custody; the VPS only ever serves documents signed elsewhere.

Usage:
  # fresh manifest from artifact APKs
  python scripts/sign_update_manifest.py build \
      --version 0.3.30 --version-code 34 --published-at 2026-12-20 \
      --artifact arm64-v8a=path/to/plexus-vpn-0.3.30-full-arm64-v8a.apk \
      --artifact armeabi-v7a=... --artifact x86_64=... --artifact universal=... \
      --key C:/projects/keys/plexus-vpn-update-signing-ecdsa-p256.pem \
      --out latest.json

  # re-sign an existing manifest document in place (e.g. the live one)
  python scripts/sign_update_manifest.py resign \
      --manifest latest.json --key <pem> --out latest-signed.json

The canonical byte contract (LF newlines, trailing LF, abi keys sorted):
    plexus-vpn-update-manifest/v1
    <version>
    <versionCode>
    <abi>|<file>|<sha256 lowercase>|<sizeBytes>   (one line per abi, sorted)

The signature covers the UTF-8 bytes of that rendering, ECDSA P-256 with
SHA-256, DER-encoded and base64'd into the signature object. It is computed
over validated normalized values, never raw JSON bytes.
"""
import argparse
import base64
import hashlib
import json
import re
import sys
from collections import OrderedDict

from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.hazmat.primitives import hashes, serialization

HEADER = "plexus-vpn-update-manifest/v1"
FILE_NAME_RE = re.compile(r"(?:plexus|muwaan)-vpn-[A-Za-z0-9.+-]+-full-[A-Za-z0-9_-]+\.apk")


def load_key(path):
    with open(path, "rb") as fh:
        return serialization.load_pem_private_key(fh.read(), password=None)


def key_id(key) -> str:
    pub_der = key.public_key().public_bytes(
        serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo)
    return hashlib.sha256(pub_der).digest()[:8].hex()


def canonical(version: str, version_code: int, artifacts: dict) -> bytes:
    lines = [HEADER, version, str(version_code)]
    for abi in sorted(artifacts):
        art = artifacts[abi]
        lines.append("|".join([abi, art["file"], art["sha256"].lower(), str(art["sizeBytes"])]))
    return ("\n".join(lines) + "\n").encode("utf-8")


def sign(key, payload: bytes) -> str:
    der = key.sign(payload, ec.ECDSA(hashes.SHA256()))
    return base64.b64encode(der).decode("ascii")


def validate_artifacts(artifacts: dict):
    if not artifacts:
        raise SystemExit("no artifacts")
    for abi, art in artifacts.items():
        if not FILE_NAME_RE.match(art["file"]):
            raise SystemExit(f"artifact file name violates the immutable scheme: {art['file']}")
        if not re.fullmatch(r"[0-9a-f]{64}", art["sha256"]):
            raise SystemExit(f"artifact sha256 must be lowercase 64-hex: {abi}")
        if int(art["sizeBytes"]) <= 0:
            raise SystemExit(f"artifact sizeBytes must be positive: {abi}")


def emit(version, version_code, published_at, artifacts, key, out_path):
    validate_artifacts(artifacts)
    payload = canonical(version, version_code, artifacts)
    manifest = OrderedDict()
    manifest["version"] = version
    manifest["versionCode"] = version_code
    if published_at:
        manifest["publishedAt"] = published_at
    manifest["artifacts"] = {abi: artifacts[abi] for abi in sorted(artifacts)}
    manifest["signature"] = OrderedDict([
        ("alg", "ECDSA_P256_SHA256"),
        ("kid", key_id(key)),
        ("value", sign(key, payload)),
    ])
    text = json.dumps(manifest, indent=2) + "\n"
    with open(out_path, "w", encoding="utf-8", newline="\n") as fh:
        fh.write(text)
    print(f"signed manifest written: {out_path} (kid {key_id(key)}, {len(artifacts)} artifacts)")


def cmd_build(args):
    artifacts = {}
    for spec in args.artifact:
        abi, sep, path = spec.partition("=")
        if not sep:
            raise SystemExit(f"bad --artifact spec: {spec}")
        with open(path, "rb") as fh:
            data = fh.read()
        name = path.replace("\\", "/").rsplit("/", 1)[-1]
        artifacts[abi] = {
            "file": name,
            "sha256": hashlib.sha256(data).hexdigest(),
            "sizeBytes": len(data),
        }
    emit(args.version, args.version_code, args.published_at, artifacts,
         load_key(args.key), args.out)


def cmd_resign(args):
    with open(args.manifest, encoding="utf-8") as fh:
        doc = json.load(fh)
    doc.pop("signature", None)
    artifacts = {}
    for abi, art in doc["artifacts"].items():
        artifacts[abi] = {
            "file": art["file"],
            "sha256": art["sha256"].lower(),
            "sizeBytes": int(art["sizeBytes"]),
        }
    emit(doc["version"], int(doc["versionCode"]), doc.get("publishedAt"), artifacts,
         load_key(args.key), args.out)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = parser.add_subparsers(dest="cmd", required=True)
    build = sub.add_parser("build")
    build.add_argument("--version", required=True)
    build.add_argument("--version-code", type=int, required=True)
    build.add_argument("--published-at", default=None)
    build.add_argument("--artifact", action="append", default=[])
    build.add_argument("--key", required=True)
    build.add_argument("--out", required=True)
    build.set_defaults(fn=cmd_build)
    resign = sub.add_parser("resign")
    resign.add_argument("--manifest", required=True)
    resign.add_argument("--key", required=True)
    resign.add_argument("--out", required=True)
    resign.set_defaults(fn=cmd_resign)
    args = parser.parse_args()
    args.fn(args)


if __name__ == "__main__":
    main()
