#!/usr/bin/env bash
# Stage Glean facts from the current SCIP index: convert -> schema-filter.
# The demo image (frozen 2024-06) carries an older schema, so facts for
# predicates it lacks must be dropped or `glean write` rejects them.
# Prereqs: index.scip (docker compose run --rm scip-java),
#          scip-to-glean on PATH (tools/glean/install.sh).
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"

CACHE=.glean-cache
IMAGE=ghcr.io/facebookincubator/glean/demo:latest
mkdir -p "$CACHE"

if [[ ! -f index.scip ]]; then
  echo "index.scip missing — run: docker compose run --rm scip-java" >&2
  exit 1
fi
if ! command -v scip-to-glean > /dev/null; then
  echo "scip-to-glean missing — run: tools/glean/install.sh" >&2
  exit 1
fi

scip-to-glean -i index.scip -o "$CACHE/facts.json" --language kotlin --source-root .

if [[ ! -d "$CACHE/schema/source" ]]; then
  echo "extracting image schema ..."
  cid=$(docker create --platform linux/amd64 "$IMAGE")
  docker cp "$cid:/glean-demo/schema" "$CACHE/schema-src"
  docker rm "$cid" > /dev/null
  mkdir -p "$CACHE/schema"
  mv "$CACHE/schema-src/source" "$CACHE/schema/source"
  rm -rf "$CACHE/schema-src"
fi

python3 tools/glean/filter-facts.py "$CACHE/schema/source" "$CACHE/facts.json" "$CACHE/facts2.json"
echo "staged $CACHE/facts2.json — serve with: docker compose up -d glean"