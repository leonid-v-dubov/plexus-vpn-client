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
ADGUARD_COMMIT_API = "https://api.github.com/repos/AdguardTeam/AdguardSDNSFilter/commits/gh-pages"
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


_ADGUARD_FIXED_CHARS = re.compile(r"^[a-z0-9._-]*$")


def valid_adguard_host_pattern(pattern: str) -> bool:
    parts = pattern.lower().split("*")
    if any(not _ADGUARD_FIXED_CHARS.fullmatch(part) for part in parts):
        return False
    sample = "x".join(parts)
    if len(sample) > 253 or ".." in sample or sample.startswith(".") or sample.endswith("."):
        return False
    labels = sample.split(".")
    return len(labels) >= 2 and not any(
        not label or len(label) > 63 or label.startswith("-") or label.endswith("-")
        for label in labels
    )


def adguard_host_pattern_to_regex(pattern: str, terminated: bool = True) -> str | None:
    """Convert one AdGuard host pattern into a boundary-aware Go-safe regex.

    AdGuard `*` is a zero-or-more-chars wildcard, and `||` additionally means
    the pattern may start at any subdomain boundary. The input charset is host
    characters only and the regex-significant dot is escaped, so the generated
    expression never depends on AdGuard-specific regexp syntax. The sample
    shape replaces every wildcard by one ASCII character: it is only a host
    shape validation proxy, not a matched hostname.
    """
    if not valid_adguard_host_pattern(pattern):
        return None
    parts = pattern.lower().split("*")
    body = ".*".join(part.replace(".", r"\.") for part in parts)
    return r"^(?:[a-z0-9_.-]+\.)?" + body + ("$" if terminated else "")


def adguard_wildcard_to_regex(pattern: str, terminated: bool = True) -> str | None:
    if "*" not in pattern:
        return None
    return adguard_host_pattern_to_regex(pattern, terminated=terminated)


_ADGUARD_MIN_FIXED_LABEL_CHARS = 5
_ADGUARD_MIN_FIXED_PREFIX_CHARS = 4
_ADGUARD_PUBLIC_SECOND_LEVEL_LABELS = {"ac", "co", "com", "edu", "gov", "net", "ne", "or", "org"}


def adguard_exception_domain_is_narrow(domain: str) -> bool:
    labels = domain.split(".")
    if len(labels) < 2:
        return False
    return not (len(labels) == 2 and labels[0] in _ADGUARD_PUBLIC_SECOND_LEVEL_LABELS)


def adguard_pattern_has_fixed_anchor(pattern: str) -> bool:
    """Bound the blast radius of upstream wildcard mistakes.

    A narrow rule either starts with a meaningful whole label (needed when
    only a public suffix is fixed), ends inside a fixed private domain
    boundary, or carries enough fixed text inside a non-public-suffix label.
    This is deliberately a shape heuristic, not a public suffix database: it
    rejects TLD-scale shapes such as `*.technology` and `abc*.com` without
    rejecting upstream families like `rehs.*.hu` or `lt*.tritondigital.com`.
    """
    lowered = pattern.lower()
    parts = lowered.split("*")
    fixed_prefix = parts[0]
    if fixed_prefix.endswith(".") and sum(
        character.isalnum() for character in fixed_prefix[:-1]
    ) >= _ADGUARD_MIN_FIXED_PREFIX_CHARS:
        return True

    if not lowered.endswith("*"):
        fixed_suffix = parts[-1]
        if "." in fixed_suffix:
            suffix_domain = fixed_suffix[1:] if fixed_suffix.startswith(".") else fixed_suffix.split(".", 1)[1]
            labels = suffix_domain.split(".")
            if len(labels) >= 2 and not (len(labels) == 2 and labels[0] in _ADGUARD_PUBLIC_SECOND_LEVEL_LABELS):
                return True

    chunks = lowered.split(".")
    for index, chunk in enumerate(chunks):
        terminal_public_suffix = index == len(chunks) - 1 and "*" not in chunk and len(chunks) > 1
        if terminal_public_suffix:
            continue
        if sum(character.isalnum() for character in chunk.replace("*", "")) >= _ADGUARD_MIN_FIXED_LABEL_CHARS:
            return True
    return False


def parse_adguard_host_pattern(rule_body: str, allow_modifiers: bool) -> tuple[str, bool] | None:
    """Parse the plain host part of one adblock-style DNS rule body."""
    if "$" in rule_body:
        if not allow_modifiers:
            return None
        rule_body = rule_body.split("$", 1)[0]
    if rule_body.endswith("^|"):
        rule_body = rule_body[:-2]
        terminated = True
    elif "^" in rule_body:
        if rule_body.count("^") != 1 or not rule_body.endswith("^"):
            return None
        rule_body = rule_body[:-1]
        terminated = True
    else:
        terminated = False
    if not rule_body or "|" in rule_body:
        return None
    return rule_body.strip().lower(), terminated


def _domain_or_parent_present(domain: str, domains: set[str]) -> bool:
    labels = domain.split(".")
    return any(".".join(labels[index:]) in domains for index in range(len(labels)))


def extract_adguard_entries(
    text: str,
    covered_domains: set[str] | None = None,
) -> tuple[set[DomainEntry], set[DomainEntry], dict[str, int]]:
    """Extract AdGuard wildcard blockers and their scoped exceptions.

    Loyalsoldier's CATEGORY-ADS-ALL is already a merged exact-host dataset, so
    AdGuard rules such as `lt*.tritondigital.com` disappear from it entirely:
    neither Domain nor Full can represent a wildcard inside a hostname label.
    Block wildcards are emitted separately from host-level exceptions here;
    the runtime orders the exception category before the wildcard block
    category, which expresses upstream exceptions without negative regex
    constructs or dropping broad-but-valuable block rules.
    """
    candidates: set[tuple[str, bool]] = set()
    exact_exceptions: set[str] = set()
    pattern_exceptions: set[tuple[str, bool]] = set()
    exception_rules = 0
    invalid_exception_rules = 0
    modifier_exception_rules = 0
    broad_exception_rules = 0
    for raw_line in text.splitlines():
        line = raw_line.strip()
        if line.startswith("@@||"):
            if "$" in line:
                modifier_exception_rules += 1
                continue
            parsed = parse_adguard_host_pattern(line[4:], allow_modifiers=False)
            if parsed is None:
                invalid_exception_rules += 1
                continue
            exception_rules += 1
            body, terminated = parsed
            if "*" in body or not terminated:
                pattern_exceptions.add(parsed)
            else:
                normalized = normalize_domain(body)
                if normalized is None:
                    invalid_exception_rules += 1
                elif not adguard_exception_domain_is_narrow(normalized):
                    broad_exception_rules += 1
                else:
                    exact_exceptions.add(normalized)
        elif line.startswith("||"):
            parsed = parse_adguard_host_pattern(line[2:], allow_modifiers=False)
            if parsed is not None and "*" in parsed[0]:
                candidates.add(parsed)

    exception_entries: set[DomainEntry] = {
        DomainEntry(DOMAIN_DOMAIN, value) for value in exact_exceptions
    }
    for pattern, terminated in sorted(pattern_exceptions):
        regex = adguard_host_pattern_to_regex(pattern, terminated=terminated)
        if regex is None:
            invalid_exception_rules += 1
            continue
        if not adguard_pattern_has_fixed_anchor(pattern):
            broad_exception_rules += 1
            continue
        try:
            re.compile(regex)
        except re.error:
            invalid_exception_rules += 1
            continue
        exception_entries.add(DomainEntry(DOMAIN_REGEX, regex))

    result: set[DomainEntry] = set()
    stats = {
        "candidateRules": len(candidates),
        "invalidRules": 0,
        "broadRules": 0,
        "coveredByBase": 0,
        "keptEntries": 0,
        "exceptionRules": exception_rules,
        "invalidExceptionRules": invalid_exception_rules,
        "modifierExceptionRules": modifier_exception_rules,
        "broadExceptionRules": broad_exception_rules,
        "regexExceptionRules": len(pattern_exceptions),
        "keptExceptionEntries": 0,
    }
    covered_domains = covered_domains or set()
    for pattern, terminated in sorted(candidates):
        fixed_suffix = pattern.rsplit("*", 1)[-1]
        if terminated and fixed_suffix.startswith("."):
            suffix = normalize_domain(fixed_suffix[1:])
            if suffix is not None and _domain_or_parent_present(suffix, covered_domains):
                stats["coveredByBase"] += 1
                continue
        regex = adguard_wildcard_to_regex(pattern, terminated=terminated)
        if regex is None:
            stats["invalidRules"] += 1
            continue
        if not adguard_pattern_has_fixed_anchor(pattern):
            stats["broadRules"] += 1
            continue
        try:
            re.compile(regex)
        except re.error:
            stats["invalidRules"] += 1
            continue
        result.add(DomainEntry(DOMAIN_REGEX, regex))
    stats["keptEntries"] = len(result)
    stats["keptExceptionEntries"] = len(exception_entries)
    return result, exception_entries, stats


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


def download_adguard(work_dir: Path, requested_commit: str | None = None) -> tuple[bytes, SourceInfo, str]:
    api = ADGUARD_COMMIT_API if requested_commit is None else (
        f"https://api.github.com/repos/AdguardTeam/AdguardSDNSFilter/commits/{requested_commit}"
    )
    commit = fetch_json(api)
    commit_sha = str(commit.get("sha") or "")
    if not re.fullmatch(r"[0-9a-f]{40}", commit_sha):
        raise RuntimeError("could not resolve an AdGuard gh-pages commit")
    commit_date = str(((commit.get("commit") or {}).get("committer") or {}).get("date") or "unknown")
    url = f"https://raw.githubusercontent.com/AdguardTeam/AdguardSDNSFilter/{commit_sha}/Filters/filter.txt"
    payload = fetch_bytes(url)
    (work_dir / "adguard-dns-filter.txt").write_bytes(payload)
    return payload, SourceInfo(
        name="AdGuard DNS filter wildcard host rules",
        license="GPL-3.0",
        url=url,
        version=commit_sha,
        sha256=sha256_hex(payload),
    ), commit_date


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

    adguard_payload, adguard_source, adguard_date = download_adguard(work_dir, args.adguard_commit)
    base_domains = {entry.value for entry in adtrack_entries if entry.kind == DOMAIN_DOMAIN}
    adguard_block_entries, adguard_exception_entries, adguard_stats = extract_adguard_entries(
        adguard_payload.decode("utf-8", "replace"),
        covered_domains=base_domains,
    )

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
    adwild_sorted = sorted(adguard_block_entries, key=lambda item: (item.kind, item.value))
    adex_sorted = sorted(adguard_exception_entries, key=lambda item: (item.kind, item.value))
    threat_sorted = sorted(threat_entries, key=lambda item: (item.kind, item.value))
    artifact = encode_geosite_list([
        ("ADTRACK", adtrack_sorted),
        ("ADWILD", adwild_sorted),
        ("ADEX", adex_sorted),
        ("THREAT", threat_sorted),
    ])
    if len(artifact) > MAX_ARTIFACT_BYTES:
        raise RuntimeError(f"artifact exceeds {MAX_ARTIFACT_BYTES} bytes")

    parsed = parse_geosite_list(artifact)
    expected_counts = {
        "ADTRACK": len(adtrack_sorted),
        "ADWILD": len(adwild_sorted),
        "ADEX": len(adex_sorted),
        "THREAT": len(threat_sorted),
    }
    for code, expected_count in expected_counts.items():
        if len(parsed.get(code, [])) != expected_count:
            raise RuntimeError(f"{code} protobuf round-trip count mismatch")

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
        f"adWildcardEntries={len(adwild_sorted)}",
        f"adExceptionEntries={len(adex_sorted)}",
        f"threatEntries={len(threat_sorted)}",
        f"adTrackSourceVersion={adtrack_source.version}",
        f"adTrackSourceSha256={adtrack_source.sha256}",
        f"adGuardSourceVersion={adguard_source.version}",
        f"adGuardSourceDate={adguard_date}",
        f"adGuardSourceSha256={adguard_source.sha256}",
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

ADWILD carries wildcard host rules extracted from the AdGuard DNS filter at
commit {adguard_source.version} ({adguard_date}), licensed GPL-3.0:
{adguard_source.url}
Source SHA-256: {adguard_source.sha256}
Those rules are converted into xray regex entries because exact-host geosite
inputs cannot represent wildcards inside hostnames (for example audio
ad-delivery host families). ADEX carries exact-host and wildcard exceptions
declared by the same filter; the client evaluates ADEX after the independent
exact-host/security categories but before ADWILD, so exceptions scope the added
wildcard coverage without weakening the base blocklists. Modifier-scoped rules
are skipped rather than broadened.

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
          f"(source {adtrack_stats['sourceEntries']}, unsupported {adtrack_stats['unsupportedKinds']}, "
          f"invalid {adtrack_stats['invalidDomains']})")
    print(f"ADWILD entries: {len(adwild_sorted)} "
          f"(wildcard candidates {adguard_stats['candidateRules']}, covered {adguard_stats['coveredByBase']}, "
          f"broad {adguard_stats['broadRules']}, invalid-wildcards {adguard_stats['invalidRules']})")
    print(f"ADEX entries: {len(adex_sorted)} "
          f"(exceptions {adguard_stats['exceptionRules']}, regex-needed {adguard_stats['regexExceptionRules']}, "
          f"invalid {adguard_stats['invalidExceptionRules']}, modifier-skipped {adguard_stats['modifierExceptionRules']}, "
          f"broad {adguard_stats['broadExceptionRules']})")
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
    parser.add_argument("--adguard-commit", default=None,
                        help="pin the AdGuard gh-pages commit instead of using latest")
    parser.add_argument("--shadowwhisperer-commit", default=None,
                        help="pin the ShadowWhisperer commit instead of using master")
    parser.add_argument("--output", default=str(ROOT / "androidApp" / "src" / "full" / "assets" / "dns-filter" / "plexus-filter.datgz"))
    parser.add_argument("--manifest", default=str(ROOT / "androidApp" / "src" / "full" / "assets" / "dns-filter" / "plexus-filter.manifest"))
    parser.add_argument("--notice", default=str(ROOT / "androidApp" / "src" / "full" / "assets" / "dns-filter" / "NOTICE.txt"))
    return parser


if __name__ == "__main__":
    sys.exit(build(argument_parser().parse_args()))
