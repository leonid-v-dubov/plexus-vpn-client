# Rebuilding libXray.aar with the TLS sniffing patch

`libs/libXray.aar` is a locally rebuilt artifact, not the official
`XTLS/libXray` release binary. The rebuild exists because the pinned upstream
release `v26.11.9` cannot sniff a TLS ClientHello that arrives split across
several TCP reads: the sniffer returned `ErrNoClue` for an incomplete record,
the dispatcher burned its two attempts in milliseconds and abandoned sniffing,
so domain routing rules (the per-country RU bypass) silently never matched and
the traffic went to the proxy instead of direct. Post-quantum ClientHellos
(Chrome ML-KEM, >1400 bytes) hit this constantly; small hellos (curl, Java)
fit in one segment and masked the bug in simple probes.

Upstream state:

- XTLS/Xray-core#7286 — the incomplete-record root cause (closed by #7544,
  merged 2026-12-07 but not yet in any release)
- XTLS/Xray-core#7540 — ClientHello fragmented over several TLS records
  (rare in browsers, but RFC 8446 §5.1-legal); fixed by open PR #7542

The patch applied here is the head of upstream PR #7542
(`amstedy/Xray-core` commit `72963355ef19186f6e438f37cf2417078f4eee68`),
backported onto pristine `v26.11.9` — it includes the #7544-equivalent
incomplete-record handling, multi-record reassembly and strict header
validation, plus the dispatcher `payload.IsFull()` early exit from the same PR.

## Reproduction

1. Download and unpack `https://github.com/XTLS/Xray-core/archive/refs/tags/v26.11.9.tar.gz`.
2. Apply `patches/tls-sniff-multirecord.patch` (`patch -p1` inside the tree;
   paths are `a/`/`b/`-prefixed relative to the xray-core root).
3. Optionally copy the upstream PR test files for verification:
   `common/protocol/tls/sniff_test.go` and `app/dispatcher/sniffer_test.go`
   from the PR head, then `go test ./common/protocol/tls/ ./app/dispatcher/`.
4. Build through the libXray wrapper with a `replace` directive pointing at
   the patched tree (module `github.com/xtls/libxray v1.261109.0`):

   ```
   gomobile bind -ldflags '-s -w -checklinkname=0' -target android \
     -androidapi 24 -o libXray.aar github.com/xtls/libxray
   ```

   `-checklinkname=0` is the documented workaround for `wlynxg/anet`'s
   `net.zoneCache` linkname on current Go; `-s -w` keeps the artifact at the
   official size profile (~32 MB per ABI unstripped-by-default otherwise).
   For byte-reproducible output add `-buildid=` to the ldflags and export
   `GOFLAGS=-trimpath`: the stock build embeds a random per-link build id and
   the random `gomobile-work` tempdir prefix in the generated gobind file
   paths, so unflagged rebuilds differ in exactly those regions even when
   every input is identical.
5. Verify the artifact hash matches `libs/UPSTREAM.json` `aarSha256`.

Once an official `XTLS/libXray` release contains both fixes, delete this file
and the patch, pin the official artifact again and restore the original
`UPSTREAM.json` provenance format.
