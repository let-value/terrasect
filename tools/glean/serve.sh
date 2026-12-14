#!/usr/bin/env bash
# Inside the glean compose service: load the staged facts into the persistent
# DB (when they changed since the last load), then serve glean-server + the
# Hyperlink UI. Mounted paths: /sources (repo, ro), /facts (staged cache, ro),
# /db (named volume).
set -euo pipefail

FACTS=/facts/facts2.json
DB=/db
MARKER="$DB/.loaded-sha"
SCHEMA=/glean-demo/schema/source
REPO=terrasect/0

cd /glean-demo

if [[ ! -f "$FACTS" ]]; then
  echo "no staged facts at $FACTS — run tools/glean/refresh.sh on the host first" >&2
  exit 1
fi

sha=$(sha256sum "$FACTS" | awk '{print $1}')
if [[ ! -d "$DB/terrasect" || "$(cat "$MARKER" 2> /dev/null || true)" != "$sha" ]]; then
  echo "loading facts into $DB ..."
  rm -rf "$DB/terrasect"
  G="glean --db-root $DB --schema dir:$SCHEMA"
  $G create --repo "$REPO" > /dev/null
  $G write --repo "$REPO" "$FACTS" > /dev/null
  $G complete --repo "$REPO" > /dev/null
  $G derive --repo "$REPO" scip.DefinitionLocation > /dev/null
  $G derive --repo "$REPO" scip.ReferenceLocation > /dev/null
  $G finish --repo "$REPO" > /dev/null
  echo "$sha" > "$MARKER"
  echo "loaded."
fi

bin/glean-server --db-root "$DB" --schema "$SCHEMA" --port 12345 &
sleep 3
echo "Glean UI: http://localhost:8888 (server :12345, repo terrasect/0)"
exec bin/glean-hyperlink --service localhost:12345 --repo terrasect --root /sources --http 8888