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
            ("ADWILD", [builder.DomainEntry(builder.DOMAIN_REGEX, r"^ad.*\.example$")]),
            ("ADEX", [builder.DomainEntry(builder.DOMAIN_DOMAIN, "good.example")]),
            ("THREAT", [builder.DomainEntry(builder.DOMAIN_FULL, "bad.example")]),
        ])

        parsed = builder.parse_geosite_list(artifact)

        self.assertEqual(["ADEX", "ADTRACK", "ADWILD", "THREAT"], sorted(parsed))
        self.assertEqual([builder.DomainEntry(builder.DOMAIN_DOMAIN, "ads.example")], parsed["ADTRACK"])
        self.assertEqual([builder.DomainEntry(builder.DOMAIN_REGEX, r"^ad.*\.example$")], parsed["ADWILD"])
        self.assertEqual([builder.DomainEntry(builder.DOMAIN_DOMAIN, "good.example")], parsed["ADEX"])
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

    def test_adguard_wildcard_conversion_is_anchored_and_escaped(self):
        regex = builder.adguard_wildcard_to_regex("LT*.TritonDigital.COM")

        self.assertEqual(r"^(?:[a-z0-9_.-]+\.)?lt.*\.tritondigital\.com$", regex)
        self.assertRegex("lt42.tritondigital.com", regex)
        self.assertRegex("lt42.eu.tritondigital.com", regex)
        self.assertRegex("x.lt42.tritondigital.com", regex)
        self.assertNotRegex("xlt42.tritondigital.com", regex)
        self.assertNotRegex("lt42.tritondigital.com.example", regex)

    def test_adguard_host_conversion_supports_exact_unterminated_exceptions(self):
        regex = builder.adguard_host_pattern_to_regex("Analytics.Example.COM", terminated=False)

        self.assertEqual(r"^(?:[a-z0-9_.-]+\.)?analytics\.example\.com", regex)
        self.assertRegex("x.analytics.example.com.suffix", regex)

    def test_adguard_wildcard_conversion_preserves_unterminated_rules(self):
        regex = builder.adguard_wildcard_to_regex("log*-normal-*.tiktokv.com", terminated=False)

        self.assertEqual(r"^(?:[a-z0-9_.-]+\.)?log.*-normal-.*\.tiktokv\.com", regex)
        self.assertRegex("log1-normal-2.tiktokv.com.suffix", regex)

    def test_adguard_wildcard_conversion_rejects_non_host_shapes(self):
        for pattern in ("bondzgi*.", "adx-*.dbankcloud.", "bad space*.example", "nodot*"):
            self.assertIsNone(builder.adguard_wildcard_to_regex(pattern), pattern)

    def test_adguard_host_pattern_parser_handles_end_markers_and_modifiers(self):
        self.assertEqual(
            ("cdn.us*.exponea.com", True),
            builder.parse_adguard_host_pattern("cdn.us*.exponea.com^|", allow_modifiers=True),
        )
        self.assertEqual(
            ("pixel*.adswizz.com", False),
            builder.parse_adguard_host_pattern("pixel*.adswizz.com", allow_modifiers=False),
        )
        self.assertIsNone(builder.parse_adguard_host_pattern("ads*.example.com^$dnstype=A", allow_modifiers=False))
        self.assertEqual(
            ("ads*.example.com", True),
            builder.parse_adguard_host_pattern("ads*.example.com^$dnstype=A", allow_modifiers=True),
        )

    def test_adguard_extraction_emits_blockers_and_scoped_exceptions(self):
        blocks, exceptions, stats = builder.extract_adguard_entries("""
! comment
||lt*.tritondigital.com^
||pixel*.adswizz.com^
||bondzgi*.^
@@||lt-good.tritondigital.com^
@@||cdn.us*.exponea.com^|
""", covered_domains={"adswizz.com"})

        self.assertEqual(
            {builder.DomainEntry(builder.DOMAIN_REGEX, r"^(?:[a-z0-9_.-]+\.)?lt.*\.tritondigital\.com$")},
            blocks,
        )
        self.assertEqual(
            {
                builder.DomainEntry(builder.DOMAIN_DOMAIN, "lt-good.tritondigital.com"),
                builder.DomainEntry(builder.DOMAIN_REGEX, r"^(?:[a-z0-9_.-]+\.)?cdn\.us.*\.exponea\.com$"),
            },
            exceptions,
        )
        self.assertEqual(3, stats["candidateRules"])
        self.assertEqual(1, stats["coveredByBase"])
        self.assertEqual(1, stats["invalidRules"])
        self.assertEqual(2, stats["exceptionRules"])
        self.assertEqual(1, stats["regexExceptionRules"])
        self.assertEqual(2, stats["keptExceptionEntries"])

    def test_adguard_extraction_keeps_blockers_that_overlap_exceptions(self):
        blocks, exceptions, stats = builder.extract_adguard_entries("""
||cdn*.example.com^
@@||cdn.us*.example.com^
""")

        self.assertEqual(
            {builder.DomainEntry(builder.DOMAIN_REGEX, r"^(?:[a-z0-9_.-]+\.)?cdn.*\.example\.com$")},
            blocks,
        )
        self.assertEqual(
            {builder.DomainEntry(builder.DOMAIN_REGEX, r"^(?:[a-z0-9_.-]+\.)?cdn\.us.*\.example\.com$")},
            exceptions,
        )
        self.assertEqual(1, stats["keptEntries"])
        self.assertEqual(1, stats["keptExceptionEntries"])

    def test_unterminated_wildcard_is_not_redundant_with_base_parent_coverage(self):
        blocks, _, stats = builder.extract_adguard_entries("""
||pixel*.adswizz.com
""", covered_domains={"adswizz.com"})

        self.assertEqual(1, len(blocks))
        self.assertEqual(0, stats["coveredByBase"])

    def test_unterminated_wildcard_and_exact_exception_are_both_emitted(self):
        blocks, exceptions, stats = builder.extract_adguard_entries("""
||pixel*.adswizz.com
@@||pixel1.adswizz.com.evil^
""")

        self.assertEqual(1, len(blocks))
        self.assertEqual({builder.DomainEntry(builder.DOMAIN_DOMAIN, "pixel1.adswizz.com.evil")}, exceptions)
        self.assertEqual(1, stats["keptEntries"])
        self.assertEqual(1, stats["keptExceptionEntries"])

    def test_adguard_wildcard_extraction_keeps_regex_entries(self):
        blocks, _, stats = builder.extract_adguard_entries("""
||adapi*.boomplaymusic.com^
""")

        self.assertEqual(
            {builder.DomainEntry(builder.DOMAIN_REGEX, r"^(?:[a-z0-9_.-]+\.)?adapi.*\.boomplaymusic\.com$")},
            blocks,
        )
        self.assertEqual(1, stats["keptEntries"])

    def test_fixed_anchor_guard_distinguishes_tld_scale_from_host_families(self):
        for pattern in (
            "lt*.tritondigital.com",
            "rehs.*.hu",
            "putrr*.com",
            "real*traf.ru",
            "*two-gun-volley.pages.dev",
            "q*-publick.club",
        ):
            self.assertTrue(builder.adguard_pattern_has_fixed_anchor(pattern), pattern)
        for pattern in ("*.com", "*.technology", "a*.com", "abc*.com", "abcd*.com", "*.co.uk"):
            self.assertFalse(builder.adguard_pattern_has_fixed_anchor(pattern), pattern)

    def test_broad_wildcards_are_rejected_without_dropping_host_families(self):
        blocks, _, stats = builder.extract_adguard_entries("""
||*.com^
||a*.com^
||abc*.com^
||putrr*.com^
""")

        self.assertEqual(
            {builder.DomainEntry(builder.DOMAIN_REGEX, r"^(?:[a-z0-9_.-]+\.)?putrr.*\.com$")},
            blocks,
        )
        self.assertEqual(3, stats["broadRules"])
        self.assertEqual(1, stats["keptEntries"])

    def test_broad_and_modifier_scoped_exceptions_are_not_broadened(self):
        _, exceptions, stats = builder.extract_adguard_entries("""
@@||*.com^
@@||com^
@@||ads.example.com^$dnstype=A
""")

        self.assertEqual(set(), exceptions)
        self.assertEqual(2, stats["broadExceptionRules"])
        self.assertEqual(1, stats["modifierExceptionRules"])


if __name__ == "__main__":
    unittest.main()
