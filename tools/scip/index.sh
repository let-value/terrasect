#!/usr/bin/env bash
# Build the SCIP semantic index (definitions + cross-file references) for the
# active Terrasect development version.
#
# Usage:
#   tools/scip/index.sh                  # index :common:<active> main + test sources
#   tools/scip/index.sh <gradle tasks>   # index custom task list instead
#
# Requires: JDK 17+, scip-java on PATH or at ~/.local/bin/scip-java, and
# network access for Minecraft/Fabric dependencies on a cold Gradle cache.
# Also the command of the root compose.yaml `scip-java` service — inside that
# container scip-java is on PATH and the repo is mounted at /sources.
# Output: index.scip at the repo root (git-ignored).
set -euo pipefail
cd "$(dirname "$0")/../.."

if [[ -n "${SCIP_JAVA:-}" ]]; then
  :
elif command -v scip-java >/dev/null 2>&1; then
  SCIP_JAVA="$(command -v scip-java)"
elif [[ -x "$HOME/.local/bin/scip-java" ]]; then
  SCIP_JAVA="$HOME/.local/bin/scip-java"
else
  cat >&2 <<'EOF'
scip-java not found. Install it with coursier:
  cs bootstrap --assembly -o ~/.local/bin/scip-java \
    org.scip-code:scip-java:<latest> --main org.scip_code.scip_java.ScipJava
Check the latest version at https://repo1.maven.org/maven2/org/scip-code/scip-java/
EOF
  exit 1
fi

VERSION="$(sed -n 's/.*stonecutter active "\([^"]*\)".*/\1/p' stonecutter.gradle.kts)"
if [[ -z "$VERSION" ]]; then
  echo "Could not determine the active version from stonecutter.gradle.kts" >&2
  exit 1
fi

if [[ $# -gt 0 ]]; then
  TASKS=("$@")
else
  # clean first: up-to-date compile tasks produce no SCIP shards or Kotlin
  # config dumps, so the index would silently miss everything.
  TASKS=(":common:${VERSION}:clean" ":common:${VERSION}:testClasses")
fi

echo "==> Indexing ${TASKS[*]}" >&2
if [[ -x "$SCIP_JAVA" ]]; then
  exec "$SCIP_JAVA" index -- "${TASKS[@]}"
else
  exec java -jar "$SCIP_JAVA" index -- "${TASKS[@]}"
fi