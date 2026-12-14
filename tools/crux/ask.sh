#!/usr/bin/env bash
# Call a Crux MCP tool over stdio and print its text result.
#
# Usage:
#   tools/crux/ask.sh <tool> ['<json-args>']
#   tools/crux/ask.sh scip_map '{"names":["Traverser"]}'
#   tools/crux/ask.sh scip_dead '{"path_prefix":"common/","limit":30}'
#   tools/crux/ask.sh scip_architecture '{"scope":"common/src/main/kotlin/terrasect/definition","direction":"incoming"}'
#
# Syncs .scip-nav/index.scip from the repo-root index and injects
# project_root automatically. Runs the server with --profile full so the
# search/def/refs/callers/dead tools are available.
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"

CRUX="${CRUX:-crux}"
if ! command -v "$CRUX" > /dev/null; then
  echo "crux not on PATH — run: tools/crux/install.sh" >&2
  exit 1
fi

TOOL="${1:?usage: ask.sh <tool> [json-args]}"
ARGS="${2:-}"

if [[ ! -f index.scip ]]; then
  echo "index.scip missing — run: docker compose run --rm scip-java" >&2
  exit 1
fi
if [[ ! -f .scip-nav/index.scip || index.scip -nt .scip-nav/index.scip ]]; then
  mkdir -p .scip-nav
  cp index.scip .scip-nav/index.scip
fi

REQUEST=$(python3 - "$TOOL" "$ARGS" "$PWD" <<'PY'
import json, sys
tool, raw, root = sys.argv[1], sys.argv[2] or "{}", sys.argv[3]
arguments = json.loads(raw)
arguments["project_root"] = root
print(json.dumps({
    "jsonrpc": "2.0", "id": 2, "method": "tools/call",
    "params": {"name": tool, "arguments": arguments},
}))
PY
)

RUNNER=("$CRUX" --profile full)
if command -v timeout > /dev/null; then
  RUNNER=(timeout 120 "${RUNNER[@]}")
fi

printf '%s\n' \
  '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2024-11-05","capabilities":{},"clientInfo":{"name":"ask","version":"1.0"}}}' \
  '{"jsonrpc":"2.0","method":"notifications/initialized"}' \
  "$REQUEST" \
  | "${RUNNER[@]}" 2> /dev/null \
  | python3 -c '
import json, sys
for line in sys.stdin:
    line = line.strip()
    if not line:
        continue
    try:
        msg = json.loads(line)
    except json.JSONDecodeError:
        continue
    if msg.get("id") == 2 and "result" in msg:
        result = msg["result"]
        text = "".join(
            c.get("text", "") for c in result.get("content", []) if c.get("type") == "text"
        )
        print(text)
        if result.get("isError"):
            sys.exit(1)
'