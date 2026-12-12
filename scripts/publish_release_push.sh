#!/usr/bin/env bash
# Publish the data-only VPN release hint through the internal plexus-push endpoint.
# Usage: scripts/publish_release_push.sh <version> <versionCode>
set -euo pipefail

if [ "$#" -ne 2 ]; then
  echo "usage: $0 <version> <versionCode>" >&2
  exit 2
fi

VERSION="$1"
VERSION_CODE="$2"
if ! printf '%s' "$VERSION" | grep -Eq '^[0-9A-Za-z.+-]{1,40}$'; then
  echo "invalid version: $VERSION" >&2
  exit 2
fi
if ! printf '%s' "$VERSION_CODE" | grep -Eq '^[0-9]+$' || [ "$VERSION_CODE" -lt 1 ]; then
  echo "invalid versionCode: $VERSION_CODE" >&2
  exit 2
fi

SSH_TARGET="${SSH_TARGET:?set SSH_TARGET to the deploy user@host}"
SSH_KEY="${SSH_KEY:?set SSH_KEY to the deploy private key path}"
CONTAINER="${PUSH_CONTAINER:?set PUSH_CONTAINER to the push service container name}"
PAYLOAD="$(printf '{"version":"%s","versionCode":%s}' "$VERSION" "$VERSION_CODE")"

printf '%s' "$PAYLOAD" | ssh -i "$SSH_KEY" -o BatchMode=yes "$SSH_TARGET" \
  "docker exec -i '$CONTAINER' sh -c 'curl -fsS -o /dev/null -w \"%{http_code}\" -X POST -H \"X-Internal-Token: \$INTERNAL_API_TOKEN\" -H \"Content-Type: application/json\" --data-binary @- http://localhost:8080/internal/vpn/release-push'"
echo " release push accepted for $VERSION ($VERSION_CODE)"
