#!/usr/bin/env python3
"""Build the bundled Plexus DNS-filter geosite artifact.

The script intentionally uses a small local protobuf encoder instead of a
generated protobuf dependency: the geosite schema is stable and the artifact
must be auditable in a fresh checkout.
"""

from __future__ import annotations

import argparse
import gzip
import hashlib
import ipaddress
import json
import re
import sys
import urllib.request
from dataclasses import dataclass
from datetime import datetime, timezone
from pathlib import Path
from typing import Iterable

ROOT = Path(__file__).resolve().parents[1]
LOYALSOLDIER_RELEASE_API = "https://api.github.com/repos/Loyalsoldier/v2ray-rules-dat/releases/latest"
SHADOWWHISPERER_COMMIT_API = "https://api.github.com/repos/ShadowWhisperer/BlockLists/commits/master"
SHADOWWHISPERER_REPO = "https://github.com/ShadowWhisperer/BlockLists"
USER_AGENT = "plexus-vpn-filter-build/1.0"
MAX_ARTIFACT_BYTES = 32 * 1024 * 1024

DOMAIN_SUBSTR = 0
DOMAIN_REGEX = 1
DOMAIN_DOMAIN = 2
DOMAIN_FULL = 3


@dataclass(frozen=True, order=True)
class DomainEntry:
    kind: int
    value: str


@dataclass(frozen=True)
class SourceInfo:
    name: str
    license: str
    url: str
    version: str
    sha256: str


def sha256_hex(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def read_varint(buf: bytes, pos: int, end: int) -> tuple[int, int]:
    value = 0
    shift = 0
    while pos < end and shift < 70:
        byte = buf[pos]
        pos += 1
        value |= (byte & 0x7F) << shift
        if not byte & 0x80:
            return value, pos
        shift += 7
    raise ValueError("invalid protobuf varint")


def protobuf_fields(buf: bytes) -> Iterable[tuple[int, int, object]]:
    pos = 0
    end = len(buf)
    while pos < end:
        key, pos = read_varint(buf, pos, end)
        field_number = key >> 3
        wire_type = key & 7
        if field_number == 0:
            raise ValueError("protobuf field number zero")
        if wire_type == 0:
            value, pos = read_varint(buf, pos, end)
        elif wire_type == 1:
            if pos + 8 > end:
                raise ValueError("truncated fixed64")
            value = buf[pos:pos + 8]
            pos += 8
        elif wire_type == 2:
            length, pos = read_varint(buf, pos, end)
            if length < 0 or pos + length > end:
                raise ValueError("truncated length-delimited field")
            value = buf[pos:pos + length]
            pos += length
        elif wire_type == 5:
            if pos + 4 > end:
                raise ValueError("truncated fixed32")
            value = buf[pos:pos + 4]
            pos += 4
        else:
            raise ValueError(f"unsupported protobuf wire type {wire_type}")
        yield field_number, wire_type, value
    if pos != end:
        raise ValueError("protobuf parser overrun")


def encode_varint(value: int) -> bytes:
    if value < 0:
        raise ValueError("negative varint")
    out = bytearray()
    while value >= 0x80:
        out.append((value & 0x7F) | 0x80)
        value >>= 7
    out.append(value)
    return bytes(out)


def protobuf_key(field_number: int, wire_type: int) -> bytes:
    return encode_varint((field_number << 3) | wire_type)


def protobuf_bytes_field(field_number: int, payload: bytes) -> bytes:
    return protobuf_key(field_number, 2) + encode_varint(len(payload)) + payload


def encode_domain(entry: DomainEntry) -> bytes:
    value = entry.value.encode("utf-8")
    out = bytearray()
    if entry.kind:
        out += protobuf_key(1, 0) + encode_varint(entry.kind)
    out += protobuf_bytes_field(2, value)
    return bytes(out)


def encode_geosite(code: str, entries: Iterable[DomainEntry]) -> bytes:
    out = bytearray(protobuf_bytes_field(1, code.encode("ascii")))
    for entry in entries:
        out += protobuf_bytes_field(2, encode_domain(entry))
    return bytes(out)


def encode_geosite_list(categories: list[tuple[str, list[DomainEntry]]]) -> bytes:
    out = bytearray()
    for code, entries in categories:
        out += protobuf_bytes_field(1, encode_geosite(code, entries))
    return bytes(out)


def parse_domain_message(payload: bytes) -> DomainEntry:
    kind = DOMAIN_SUBSTR
    value = ""
    for field_number, wire_type, field_value in protobuf_fields(payload):
        if field_number == 1 and wire_type == 0:
            kind = int(field_value)
        elif field_number == 2 and wire_type == 2:
            value = bytes(field_value).decode("utf-8")
    if kind not in (DOMAIN_SUBSTR, DOMAIN_REGEX, DOMAIN_DOMAIN, DOMAIN_FULL) or not value:
        raise ValueError("invalid geosite domain message")
    return DomainEntry(kind, value)


def parse_geosite_entry(payload: bytes) -> tuple[str, list[DomainEntry]]:
    code = ""
    entries: list[DomainEntry] = []
    for field_number, wire_type, field_value in protobuf_fields(payload):
        if field_number == 1 and wire_type == 2:
            code = bytes(field_value).decode("ascii")
        elif field_number == 2 and wire_type == 2:
            entries.append(parse_domain_message(bytes(field_value)))
    if not code:
        raise ValueError("geosite entry without code")
    return code, entries


def parse_geosite_list(payload: bytes) -> dict[str, list[DomainEntry]]:
    result: dict[str, list[DomainEntry]] = {}
    for field_number, wire_type, field_value in protobuf_fields(payload):
        if field_number == 1 and wire_type == 2:
            code, entries = parse_geosite_entry(bytes(field_value))
            if code in result:
                raise ValueError(f"duplicate geosite code {code}")
            result[code] = entries
    return result


_DOMAIN_CHARS = re.compile(r"^[a-z0-9._-]+$")


def normalize_domain(value: str) -> str | None:
    candidate = value.strip().lower().rstrip(".")
    if candidate.startswith("*."):
        candidate = candidate[2:]
    if not candidate or len(candidate) > 253 or ".." in candidate:
        return None
    try:
        ipaddress.ip_address(candidate)
        return None
    except ValueError:
        pass
    try:
        candidate = candidate.encode("idna").decode("ascii").lower()
    except UnicodeError:
        return None
    labels = candidate.split(".")
    if any(not label or len(label) > 63 for label in labels):
        return None
    if not _DOMAIN_CHARS.fullmatch(candidate):
        return None
    if candidate in {"localhost", "local", "invalid", "test", "example"}:
        return None
    return candidate


def extract_adtrack_entries(geosite_payload: bytes) -> tuple[set[DomainEntry], dict[str, int]]:
    categories = parse_geosite_list(geosite_payload)
    source_entries = categories.get("CATEGORY-ADS-ALL")
    if source_entries is None:
        raise ValueError("CATEGORY-ADS-ALL not present in Loyalsoldier geosite")
    result: set[DomainEntry] = set()
    stats = {
        "sourceEntries": len(source_entries),
        "unsupportedKinds": 0,
        "invalidDomains": 0,
    }
    for entry in source_entries:
        if entry.kind not in (DOMAIN_DOMAIN, DOMAIN_FULL):
            stats["unsupportedKinds"] += 1
            continue
        normalized = normalize_domain(entry.value)
        if normalized is None:
            stats["invalidDomains"] += 1
            continue
        result.add(DomainEntry(entry.kind, normalized))
    stats["keptEntries"] = len(result)
    return result, stats


def parse_plain_domain_list(text: str) -> tuple[set[DomainEntry], int]:
    result: set[DomainEntry] = set()
    invalid = 0
    for raw_line in text.splitlines():
        line = raw_line.split("#", 1)[0].strip()
        if not line or line.startswith(("!", "//")):
            continue
        parts = line.split()
        token = parts[0]
        if len(parts) > 1:
            try:
                ipaddress.ip_address(parts[0])
                token = parts[1]
                if len(parts) > 2:
                    invalid += 1
                    continue
            except ValueError:
                invalid += 1
                continue
        token = token.strip().removeprefix("||")
        token = token.split("$", 1)[0].strip().removesuffix("^")
        normalized = normalize_domain(token)
        if normalized is None:
            invalid += 1
        else:
            result.add(DomainEntry(DOMAIN_DOMAIN, normalized))
    return result, invalid


def fetch_bytes(url: str) -> bytes:
    request = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
    with urllib.request.urlopen(request, timeout=60) as response:
        if response.status != 200:
            raise RuntimeError(f"GET {url} returned HTTP {response.status}")
        return response.read()


def fetch_json(url: str) -> dict:
    return json.loads(fetch_bytes(url).decode("utf-8"))


def download_loyalsoldier(work_dir: Path, release_tag: str | None = None) -> tuple[bytes, SourceInfo]:
    api = LOYALSOLDIER_RELEASE_API if release_tag is None else (
        f"https://api.github.com/repos/Loyalsoldier/v2ray-rules-dat/releases/tags/{release_tag}"
    )
    release = fetch_json(api)
    tag = str(release.get("tag_name") or "unknown")
    assets = release.get("assets") or []
    asset = next((item for item in assets if item.get("name") == "geosite.dat"), None)
    if asset is None:
        raise RuntimeError("latest Loyalsoldier release has no geosite.dat asset")
    url = str(asset["browser_download_url"])
    payload = fetch_bytes(url)
    (work_dir / "loyalsoldier-geosite.dat").write_bytes(payload)
    return payload, SourceInfo(
        name="Loyalsoldier/v2ray-rules-dat geosite.dat CATEGORY-ADS-ALL",
        license="GPL-3.0",
        url=url,
        version=tag,
        sha256=sha256_hex(payload),
    )


def download_shadowwhisperer(work_dir: Path, requested_commit: str | None = None) -> tuple[list[tuple[str, bytes]], str, str]:
    api = SHADOWWHISPERER_COMMIT_API if requested_commit is None else (
        f"https://api.github.com/repos/ShadowWhisperer/BlockLists/commits/{requested_commit}"
    )
    commit = fetch_json(api)
    commit_sha = str(commit.get("sha") or "")
    if not re.fullmatch(r"[0-9a-f]{40}", commit_sha):
        raise RuntimeError("could not resolve a ShadowWhisperer master commit")
    commit_date = str(((commit.get("commit") or {}).get("committer") or {}).get("date") or "unknown")
    payloads: list[tuple[str, bytes]] = []
    for list_name in ("Malware", "Scam"):
        url = f"https://raw.githubusercontent.com/ShadowWhisperer/BlockLists/{commit_sha}/Lists/{list_name}"
        payload = fetch_bytes(url)
        (work_dir / f"shadowwhisperer-{list_name.lower()}.txt").write_bytes(payload)
        payloads.append((list_name, payload))
    return payloads, commit_sha, commit_date


def write_lines_atomic(path: Path, lines: list[str]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    temporary = path.with_suffix(path.suffix + ".tmp")
    temporary.write_bytes(("\n".join(lines) + "\n").encode("utf-8"))
    temporary.replace(path)


def build(args: argparse.Namespace) -> int:
    work_dir = Path(args.work_dir)
    work_dir.mkdir(parents=True, exist_ok=True)

    geosite_payload, adtrack_source = download_loyalsoldier(work_dir, args.adtrack_release_tag)
    adtrack_entries, adtrack_stats = extract_adtrack_entries(geosite_payload)

    shadow_payloads, shadow_commit, shadow_date = download_shadowwhisperer(work_dir, args.shadowwhisperer_commit)
    threat_entries: set[DomainEntry] = set()
    threat_invalid = 0
    threat_parts: list[str] = []
    for list_name, payload in shadow_payloads:
        entries, invalid = parse_plain_domain_list(payload.decode("utf-8", "replace"))
        threat_entries.update(entries)
        threat_invalid += invalid
        threat_parts.append(f"{list_name}={len(entries)}")

    adtrack_sorted = sorted(adtrack_entries, key=lambda item: (item.kind, item.value))
    threat_sorted = sorted(threat_entries, key=lambda item: (item.kind, item.value))
    artifact = encode_geosite_list([
        ("ADTRACK", adtrack_sorted),
        ("THREAT", threat_sorted),
    ])
    if len(artifact) > MAX_ARTIFACT_BYTES:
        raise RuntimeError(f"artifact exceeds {MAX_ARTIFACT_BYTES} bytes")

    parsed = parse_geosite_list(artifact)
    if len(parsed.get("ADTRACK", [])) != len(adtrack_sorted):
        raise RuntimeError("ADTRACK protobuf round-trip count mismatch")
    if len(parsed.get("THREAT", [])) != len(threat_sorted):
        raise RuntimeError("THREAT protobuf round-trip count mismatch")

    compressed = gzip.compress(artifact, compresslevel=9, mtime=0)
    compressed_sha256 = sha256_hex(compressed)
    uncompressed_sha256 = sha256_hex(artifact)

    output = Path(args.output)
    output.parent.mkdir(parents=True, exist_ok=True)
    output.write_bytes(compressed)

    shadow_combined_hash = hashlib.sha256()
    for _, payload in shadow_payloads:
        shadow_combined_hash.update(len(payload).to_bytes(8, "big"))
        shadow_combined_hash.update(payload)

    built_date = datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    manifest_lines = [
        "format=1",
        "file=plexus-filter.datgz",
        "uncompressedFile=plexus-filter.dat",
        f"compressedBytes={len(compressed)}",
        f"uncompressedBytes={len(artifact)}",
        f"compressedSha256={compressed_sha256}",
        f"uncompressedSha256={uncompressed_sha256}",
        f"adTrackEntries={len(adtrack_sorted)}",
        f"threatEntries={len(threat_sorted)}",
        f"adTrackSourceVersion={adtrack_source.version}",
        f"adTrackSourceSha256={adtrack_source.sha256}",
        f"threatSourceVersion={shadow_commit}",
        f"threatSourceDate={shadow_date}",
        f"threatSourceCombinedSha256={shadow_combined_hash.hexdigest()}",
    ]
    write_lines_atomic(Path(args.manifest), manifest_lines)

    notice = f"""Plexus VPN DNS filter data

Generated: {built_date}

ADTRACK is extracted from the CATEGORY-ADS-ALL category of
Loyalsoldier/v2ray-rules-dat ({adtrack_source.version}), licensed GPL-3.0:
{adtrack_source.url}
Source SHA-256: {adtrack_source.sha256}
CATEGORY-ADS-ALL itself aggregates advertising/tracking domain intelligence from
EasyList/EasyListChina, the AdGuard DNS filter, Peter Lowe's adservers list,
Dan Pollock's hosts file and Loyalsoldier additions/removals. Rights in those
upstream materials remain with their respective authors.

THREAT combines ShadowWhisperer BlockLists Lists/Malware and Lists/Scam at
commit {shadow_commit} ({shadow_date}), licensed under the Unlicense:
{SHADOWWHISPERER_REPO}
Combined source SHA-256: {shadow_combined_hash.hexdigest()}

The data is distributed as part of the GPL-3.0-only Plexus VPN client. Upstream
list licenses and upstream attribution are retained here; Plexus does not claim
authorship of the underlying domain intelligence.
"""
    notice_path = Path(args.notice)
    notice_path.parent.mkdir(parents=True, exist_ok=True)
    notice_path.write_bytes(notice.encode("utf-8"))

    print(f"ADTRACK entries: {len(adtrack_sorted)} "
          f"(source {adtrack_stats['sourceEntries']}, "
          f"unsupported {adtrack_stats['unsupportedKinds']}, invalid {adtrack_stats['invalidDomains']})")
    print(f"THREAT entries: {len(threat_sorted)} ({', '.join(threat_parts)}, invalid {threat_invalid})")
    print(f"artifact bytes: {len(artifact)}; gzip bytes: {len(compressed)}")
    print(f"gzip sha256: {compressed_sha256}")
    print(f"output: {output}")
    return 0


def argument_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--work-dir", default=str(ROOT / "build" / "dns-filter"))
    parser.add_argument("--adtrack-release-tag", default=None,
                        help="pin the Loyalsoldier release tag instead of using latest")
    parser.add_argument("--shadowwhisperer-commit", default=None,
                        help="pin the ShadowWhisperer commit instead of using master")
    parser.add_argument("--output", default=str(ROOT / "androidApp" / "src" / "full" / "assets" / "dns-filter" / "plexus-filter.datgz"))
    parser.add_argument("--manifest", default=str(ROOT / "androidApp" / "src" / "full" / "assets" / "dns-filter" / "plexus-filter.manifest"))
    parser.add_argument("--notice", default=str(ROOT / "androidApp" / "src" / "full" / "assets" / "dns-filter" / "NOTICE.txt"))
    return parser


if __name__ == "__main__":
    sys.exit(build(argument_parser().parse_args()))
