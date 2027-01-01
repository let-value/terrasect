#!/usr/bin/env bash
set -euo pipefail
root=$(cd "$(dirname "$0")" && pwd)
: "${ASM_DIR:?Set ASM_DIR to the directory containing ASM 9.10.1 jars}"
python3 "$root/check.py"
bash "$root/test-call-sites.sh"
