#!/usr/bin/env python3
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

import build_dns_filter as builder


class BuildDnsFilterTest(unittest.TestCase):
    def test_protobuf_round_trip_preserves_categories(self):
        artifact = builder.encode_geosite_list([
            ("ADTRACK", [builder.DomainEntry(builder.DOMAIN_DOMAIN, "ads.example")]),
            ("THREAT", [builder.DomainEntry(builder.DOMAIN_FULL, "bad.example")]),
        ])

        parsed = builder.parse_geosite_list(artifact)

        self.assertEqual(["ADTRACK", "THREAT"], sorted(parsed))
        self.assertEqual([builder.DomainEntry(builder.DOMAIN_DOMAIN, "ads.example")], parsed["ADTRACK"])
        self.assertEqual([builder.DomainEntry(builder.DOMAIN_FULL, "bad.example")], parsed["THREAT"])

    def test_write_lines_atomic_uses_lf_bytes(self):
        with tempfile.TemporaryDirectory() as directory:
            target = Path(directory) / "manifest"

            builder.write_lines_atomic(target, ["format=1", "file=plexus-filter.datgz"])

            self.assertEqual(b"format=1\nfile=plexus-filter.datgz\n", target.read_bytes())

    def test_normalize_domain_accepts_parent_domain_forms(self):
        self.assertEqual("example.com", builder.normalize_domain("  *.Example.COM.  "))
        self.assertEqual("xn--hxajbheg2az3al.example", builder.normalize_domain("παράδειγμα.example"))

    def test_normalize_domain_rejects_non_domains(self):
        for value in ("", "192.0.2.1", "bad..example", "localhost", "exa mple.com"):
            self.assertIsNone(builder.normalize_domain(value), value)

    def test_plain_list_parser_accepts_hosts_and_adblock_shapes(self):
        entries, invalid = builder.parse_plain_domain_list("""
# comment
0.0.0.0 malware.example
127.0.0.1 localhost
||tracker.example^$important
plain.example
bad domain
""")

        self.assertEqual(
            {
                builder.DomainEntry(builder.DOMAIN_DOMAIN, "malware.example"),
                builder.DomainEntry(builder.DOMAIN_DOMAIN, "tracker.example"),
                builder.DomainEntry(builder.DOMAIN_DOMAIN, "plain.example"),
            },
            entries,
        )
        self.assertEqual(2, invalid)

    def test_geosite_extraction_keeps_only_exact_domain_kinds(self):
        source = builder.encode_geosite_list([
            (
                "CATEGORY-ADS-ALL",
                [
                    builder.DomainEntry(builder.DOMAIN_DOMAIN, "ads.example"),
                    builder.DomainEntry(builder.DOMAIN_FULL, "exact.example"),
                    builder.DomainEntry(builder.DOMAIN_REGEX, ".*"),
                    builder.DomainEntry(builder.DOMAIN_SUBSTR, " broad"),
                ],
            )
        ])

        entries, stats = builder.extract_adtrack_entries(source)

        self.assertEqual(
            {
                builder.DomainEntry(builder.DOMAIN_DOMAIN, "ads.example"),
                builder.DomainEntry(builder.DOMAIN_FULL, "exact.example"),
            },
            entries,
        )
        self.assertEqual(2, stats["unsupportedKinds"])


if __name__ == "__main__":
    unittest.main()
