#!/usr/bin/env bash
# Install the SCIP query CLI (`scip`) — a dependency-free static Go binary.
# Downloads the pinned release tarball for this platform, verifies the
# publisher's .sha256, and installs to $BINDIR (default ~/.local/bin).
# Bump SCIP_CLI_VERSION together with docs/CODE_INTELLIGENCE.md.
set -euo pipefail

SCIP_CLI_VERSION="${SCIP_CLI_VERSION:-v0.10.0}"
BINDIR="${BINDIR:-$HOME/.local/bin}"

os="$(uname -s | tr '[:upper:]' '[:lower:]')"
arch="$(uname -m)"
case "$arch" in
  x86_64 | amd64) arch=amd64 ;;
  arm64 | aarch64) arch=arm64 ;;
  *)
    echo "unsupported architecture: $arch" >&2
    exit 1
    ;;
esac
case "$os" in
  darwin | linux) ;;
  *)
    echo "unsupported os: $os" >&2
    exit 1
    ;;
esac

asset="scip-$os-$arch"
base="https://github.com/scip-code/scip/releases/download/$SCIP_CLI_VERSION"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT

curl -fsSL "$base/$asset.tar.gz" -o "$tmp/$asset.tar.gz"
curl -fsSL "$base/$asset.tar.gz.sha256" -o "$tmp/$asset.sha256"
if command -v sha256sum >/dev/null 2>&1; then
  (cd "$tmp" && echo "$(awk '{print $1}' "$asset.sha256")  $asset.tar.gz" | sha256sum -c -)
else
  (cd "$tmp" && echo "$(awk '{print $1}' "$asset.sha256")  $asset.tar.gz" | shasum -a 256 -c -)
fi
tar xzf "$tmp/$asset.tar.gz" -C "$tmp"
mkdir -p "$BINDIR"
install -m 0755 "$tmp/scip" "$BINDIR/scip"
"$BINDIR/scip" --version
echo "installed $BINDIR/scip — ensure $BINDIR is on PATH"