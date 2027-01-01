#!/usr/bin/env bash
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"

CRUX="${CRUX:-crux}"
if ! command -v "$CRUX" > /dev/null; then
  echo "crux not on PATH — run: tools/crux/install.sh" >&2
  exit 1
fi

exec python3 tools/crux/ask.py "$CRUX" "$@"
