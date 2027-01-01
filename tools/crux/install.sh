#!/usr/bin/env bash
# Install the Crux navigation binary (pinned, SHA256SUMS-verified release).
set -euo pipefail

CRUX_VERSION="${CRUX_VERSION:-v0.12.0}"
BINDIR="${BINDIR:-$HOME/.local/bin}"

os="$(uname -s | tr '[:upper:]' '[:lower:]')"
arch="$(uname -m)"
case "$arch" in
  x86_64 | amd64) arch=x86_64 ;;
  arm64 | aarch64) arch=aarch64 ;;
  *)
    echo "unsupported architecture: $arch" >&2
    exit 1
    ;;
esac
case "$os" in
  darwin) target="crux-$arch-apple-darwin" ;;
  linux) target="crux-$arch-unknown-linux-gnu" ;;
  *)
    echo "unsupported os: $os" >&2
    exit 1
    ;;
esac

base="https://github.com/pedr0v/crux/releases/download/$CRUX_VERSION"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT

curl -fsSL "$base/$target" -o "$tmp/crux"
curl -fsSL "$base/SHA256SUMS" -o "$tmp/SHA256SUMS"
cp "$tmp/crux" "$tmp/$target"
if command -v shasum > /dev/null; then
  (cd "$tmp" && shasum -a 256 --ignore-missing --check SHA256SUMS)
else
  (cd "$tmp" && sha256sum --ignore-missing --check SHA256SUMS)
fi

mkdir -p "$BINDIR"
install -m 0755 "$tmp/crux" "$BINDIR/crux"
"$BINDIR/crux" --version > /dev/null 2>&1 || "$BINDIR/crux" --help > /dev/null
echo "installed $BINDIR/crux ($CRUX_VERSION)"