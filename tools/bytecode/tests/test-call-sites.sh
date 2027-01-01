#!/usr/bin/env bash
set -euo pipefail

: "${ASM_DIR:?Set ASM_DIR to the directory containing ASM 9.10.1 jars}"
asm="$ASM_DIR/asm-9.10.1.jar"
[[ -f "$asm" ]] || { echo "Missing $asm" >&2; exit 2; }
if [[ -n "${JAVA_HOME:-}" ]]; then
  java="$JAVA_HOME/bin/java"
  javac="$JAVA_HOME/bin/javac"
else
  java=java
  javac=javac
fi
root=$(cd "$(dirname "$0")/.." && pwd)
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/classes"
"$javac" -g -d "$work/classes" "$root/tests/fixtures/CallSitesFixture.java"
{
  echo 'class ManyTarget { ManyTarget() {} }'
  echo 'class ManyCaller {'
  for i in $(seq 1 35); do echo "  static ManyTarget call$i() { return new ManyTarget(); }"; done
  echo '}'
} > "$work/Many.java"
"$javac" -g -d "$work/classes" "$work/Many.java"

run() {
  "$java" --class-path "$asm" "$root/CallSites.java" "$@"
}
all=$(run "$work/classes" FixtureTarget '<init>' --all-descriptors --handles)
grep -q 'targetOwnerCoverage=owner-in-scan declaredDescriptors=.*(I)V' <<<"$all"
grep -q 'targetDescriptor=()V' <<<"$all"
grep -q 'targetDescriptor=(I)V' <<<"$all"
grep -q 'potential handle, not direct call' <<<"$all"
grep -q 'source=CallSitesFixture.java line=' <<<"$all"
same_line=$(grep 'targetDescriptor=()V.*source=CallSitesFixture.java line=13' <<<"$all" | wc -l | tr -d ' ')
[[ "$same_line" == 2 ]]
ordinals=$(grep 'targetDescriptor=()V.*source=CallSitesFixture.java line=13' <<<"$all" | sed -E 's/.* insn=([0-9]+).*/\1/' | sort -u | wc -l | tr -d ' ')
[[ "$ordinals" == 2 ]]

bounded=$(run "$work/classes" FixtureTarget '<init>' '()V' --limit 1)
grep -q 'directCount=4 potentialHandleCount=0 skippedHandleCount=2' <<<"$bounded"
grep -q 'shown=1 total=4 truncated=true' <<<"$bounded"

default_bound=$(run "$work/classes" ManyTarget '<init>' '()V')
grep -q 'shown=30 total=35 truncated=true' <<<"$default_bound"
max_bound=$(run "$work/classes" ManyTarget '<init>' '()V' --limit 200)
grep -q 'shown=35 total=35 truncated=false' <<<"$max_bound"
if run "$work/classes" ManyTarget '<init>' '()V' --limit 201 >/dev/null 2>&1; then
  echo 'limit above 200 unexpectedly succeeded' >&2
  exit 1
fi

if run "$work/classes" FixtureTarget '<init>' nope >/dev/null 2>&1; then
  echo 'malformed descriptor unexpectedly succeeded' >&2
  exit 1
fi
printf 'not a class file' > "$work/classes/Broken.class"
if run "$work/classes" FixtureTarget '<init>' '()V' >"$work/partial.out" 2>"$work/partial.err"; then
  echo 'malformed class unexpectedly succeeded' >&2
  exit 1
fi
grep -q 'PARTIAL_SCAN_ERROR' "$work/partial.err"
grep -q 'PARSE_ERROR' "$work/partial.err"
mkdir -p "$work/duplicates/a-good" "$work/duplicates/z-bad"
cat > "$work/duplicates/a-good/Duplicate.java" <<'EOF'
class Duplicate { static void target() { target(); } }
EOF
cat > "$work/duplicates/z-bad/Duplicate.java" <<'EOF'
class Duplicate { static void target() {} static void target(int n) { target(); int marker = 4660; } }
EOF
"$javac" -g:none -d "$work/duplicates/a-good" "$work/duplicates/a-good/Duplicate.java"
"$javac" -g:none -d "$work/duplicates/z-bad" "$work/duplicates/z-bad/Duplicate.java"
python3 - "$work/duplicates/z-bad/Duplicate.class" <<'PYCODE'
import pathlib, sys
path = pathlib.Path(sys.argv[1])
data = path.read_bytes()
marker = bytes.fromhex('11 12 34 3c b1')
assert data.count(marker) == 1
path.write_bytes(data.replace(marker, bytes.fromhex('aa 12 34 3c b1')))
PYCODE
if run "$work/duplicates/z-bad/Duplicate.class" Duplicate target --all-descriptors >"$work/bad.out" 2>"$work/bad.err"; then
  echo 'malformed duplicate unexpectedly succeeded' >&2; exit 1
fi
grep -Fq 'targetOwnerCoverage=owner-not-in-scan declaredDescriptors=[]' "$work/bad.out"
grep -Fq 'directCount=0 ' "$work/bad.out"
grep -q 'PARSE_ERROR' "$work/bad.err"
if run "$work/duplicates" Duplicate target --all-descriptors >"$work/duplicates.out" 2>"$work/duplicates.err"; then
  echo 'malformed duplicate scan unexpectedly succeeded' >&2; exit 1
fi
grep -Fq 'targetOwnerCoverage=owner-in-scan declaredDescriptors=[()V]' "$work/duplicates.out"
grep -Fq 'directCount=1 ' "$work/duplicates.out"
grep -q 'PARSE_ERROR' "$work/duplicates.err"
grep -q 'PARTIAL_SCAN_ERROR' "$work/duplicates.err"
echo 'CallSites fixture checks passed'
