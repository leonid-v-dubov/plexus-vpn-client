"""Provision the patched xray-core tree the gocore build replaces against.

Mirrors engines/xray/patches/BUILD.md: pristine upstream v26.11.9 plus the
TLS ClientHello reassembly patch, so the combined runtime sniffs fragmented
post-quantum ClientHellos exactly like the rebuilt official artifact.
Idempotent: an already patched tree is left untouched.
"""
import os
import subprocess
import sys
import tarfile
import urllib.request

GOCORE = os.path.dirname(os.path.abspath(__file__))
TREE = os.path.join(GOCORE, "build", "xray-patched")
TARBALL = os.path.join(GOCORE, "build", "xray-core-v26.11.9.tar.gz")
PATCH = os.path.normpath(os.path.join(GOCORE, "..", "xray", "patches", "tls-sniff-multirecord.patch"))
URL = "https://github.com/XTLS/Xray-core/archive/refs/tags/v26.11.9.tar.gz"
MARKER = os.path.join(TREE, "common", "protocol", "tls", "sniff.go")


def patched_already():
    if not os.path.isfile(MARKER):
        return False
    with open(MARKER, encoding="utf-8") as fh:
        return "ErrProtoNeedMoreData" in fh.read()


PR_HEAD = "72963355ef19186f6e438f37cf2417078f4eee68"
TEST_FILES = (
    ("common/protocol/tls/sniff_test.go", "common/protocol/tls/sniff_test.go"),
    ("app/dispatcher/sniffer_test.go", "app/dispatcher/sniffer_test.go"),
)


def fetch_tests():
    """Copy the upstream PR verification tests into the tree so
    `go test ./common/protocol/tls/ ./app/dispatcher/` reproduces the
    artifact recipe's evidence. Test files never enter the bound binary."""
    for rel, dest in TEST_FILES:
        url = "https://raw.githubusercontent.com/amstedy/Xray-core/" + PR_HEAD + "/" + rel
        target = os.path.join(TREE, dest)
        if os.path.isfile(target):
            continue
        print("fetching verification test", rel)
        urllib.request.urlretrieve(url, target)


def main():
    os.makedirs(os.path.join(GOCORE, "build"), exist_ok=True)
    if patched_already():
        fetch_tests()
        print("patched tree already provisioned:", TREE)
        return 0
    if os.path.isdir(TREE):
        print("error: tree exists but does not look patched - remove it first:", TREE)
        return 1
    if not os.path.isfile(TARBALL):
        print("downloading", URL)
        urllib.request.urlretrieve(URL, TARBALL)
    print("extracting")
    with tarfile.open(TARBALL) as tar:
        tar.extractall(os.path.join(GOCORE, "build"), filter="data")
    extracted = os.path.join(GOCORE, "build", "Xray-core-26.11.9")
    if not os.path.isdir(extracted):
        candidates = [d for d in os.listdir(os.path.join(GOCORE, "build")) if d.startswith("Xray-core")]
        if len(candidates) != 1:
            print("error: cannot locate extracted tree, candidates:", candidates)
            return 1
        extracted = os.path.join(GOCORE, "build", candidates[0])
    os.rename(extracted, TREE)
    print("applying", os.path.basename(PATCH))
    result = subprocess.run(["git", "apply", "-p1", PATCH], cwd=TREE, capture_output=True, text=True)
    if result.returncode != 0:
        print("git apply failed:", result.stderr.strip() or result.stdout.strip())
        return 1
    if not patched_already():
        print("error: patch applied but the marker check failed - inspect the tree")
        return 1
    fetch_tests()
    print("patched tree ready:", TREE)
    return 0


if __name__ == "__main__":
    sys.exit(main())
