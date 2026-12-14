#!/usr/bin/env bash
# Build scip_to_glean (Glean's SCIP->facts converter) from a pinned commit.
# Upstream declares edition 2021 but uses let-chains; patch cli/Cargo.toml to
# edition 2024 locally. Re-run with GLEAN_REBUILD=1 after changing GLEAN_COMMIT.
set -euo pipefail

GLEAN_COMMIT="${GLEAN_COMMIT:-7cb28cc289b8f20ad9e5265e37053676499e4d44}"
BINDIR="${BINDIR:-$HOME/.local/bin}"
CACHE="${XDG_CACHE_HOME:-$HOME/.cache}/terrasect/glean-converter"

if [[ -x "$BINDIR/scip-to-glean" && "${GLEAN_REBUILD:-0}" != "1" ]]; then
  echo "already installed: $BINDIR/scip-to-glean (GLEAN_REBUILD=1 to force)"
  exit 0
fi

mkdir -p "$CACHE"
if [[ ! -d "$CACHE/src/.git" ]]; then
  git clone --filter=blob:none --no-checkout https://github.com/facebookincubator/Glean.git "$CACHE/src"
fi
cd "$CACHE/src"
git sparse-checkout set glean/lang/scip/indexer/scip_to_glean
git fetch --depth 1 origin "$GLEAN_COMMIT"
git checkout --force --detach FETCH_HEAD

cd glean/lang/scip/indexer/scip_to_glean
perl -pi -e 's/edition = "2021"/edition = "2024"/' cli/Cargo.toml
cargo build --release
install -m 0755 target/release/scip-to-glean "$BINDIR/scip-to-glean"
"$BINDIR/scip-to-glean" --help > /dev/null
echo "installed $BINDIR/scip-to-glean (Glean commit ${GLEAN_COMMIT:0:7})"