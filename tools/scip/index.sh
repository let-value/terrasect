#!/usr/bin/env bash
# Build the SCIP semantic index (definitions + cross-file references) for the
# active Terrasect development version.
#
# Usage:
#   tools/scip/index.sh                  # index :common:<active> main + test sources
#   tools/scip/index.sh --e2e            # include active 26.2.x GameTests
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

WORKERS="${SCIP_MAX_WORKERS:-2}"
if [[ ! "$WORKERS" =~ ^[1-9][0-9]*$ ]]; then
  echo "SCIP_MAX_WORKERS must be a positive integer" >&2
  exit 1
fi

E2E=false
if [[ "${1:-}" == "--e2e" ]]; then
  E2E=true
  shift
  if [[ "$VERSION" != "26.2.x" || $# -ne 0 ]]; then
    echo "--e2e supports active version 26.2.x only and cannot be combined with custom tasks" >&2
    exit 1
  fi
fi

GRADLE_FLAGS=(--no-parallel "--max-workers=$WORKERS" --no-build-cache --no-configuration-cache)
if [[ $# -gt 0 ]]; then
  for arg in "$@"; do
    task="${arg##*:}"
    case "$task" in
      c|cl|cle|clea|clean*|--build-cache|--configuration-cache|--parallel|--max-workers|--max-workers=*|--e2e)
        echo "Unsupported custom argument '$arg': run clean separately; use SCIP_MAX_WORKERS to set workers" >&2
        exit 1 ;;
    esac
  done
  TASKS=("$@" --rerun-tasks)
else
  CLEAN=(":common:${VERSION}:clean")
  TASKS=(":common:${VERSION}:testClasses")
  if $E2E; then
    CLEAN+=(":e2e:${VERSION}:clean")
    TASKS+=(":e2e:${VERSION}:compileGametestKotlin" ":e2e:${VERSION}:compileGametestJava")
  fi
  echo "==> Cleaning ${CLEAN[*]}" >&2
  ./gradlew "${GRADLE_FLAGS[@]}" "${CLEAN[@]}"
fi

TMP_DIR="$(mktemp -d "${PWD}/.scip-index.XXXXXXXX")"
trap 'rm -rf "$TMP_DIR"' EXIT
mkdir "$TMP_DIR/targetroot"
echo "==> Indexing ${TASKS[*]}" >&2
if [[ -x "$SCIP_JAVA" ]]; then
  SCIP_COMMAND=("$SCIP_JAVA")
else
  SCIP_COMMAND=(java -jar "$SCIP_JAVA")
fi
"${SCIP_COMMAND[@]}" index --output "$TMP_DIR/index.scip" --targetroot "$TMP_DIR/targetroot" -- "${GRADLE_FLAGS[@]}" "${TASKS[@]}"
if [[ ! -s "$TMP_DIR/index.scip" ]]; then
  echo "Indexer produced no output; previous index.scip preserved" >&2
  exit 1
fi
mv -f "$TMP_DIR/index.scip" index.scip
