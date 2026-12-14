#!/usr/bin/env python3
"""Filter scip_to_glean facts JSON down to the predicates the target Glean
schema defines, so `glean write` accepts it.

Fact predicate format: <schema>.<Name>.<version> (e.g. scip.Reference.1).
Angle schema files declare `schema <name>.<ver> {` blocks containing
`predicate <Name>:` lines; allowed key = <schema-base>.<Name>.

Usage: filter-facts.py <schema-dir> <facts-in.json> <facts-out.json>
"""

import json
import re
import sys
from collections import Counter
from pathlib import Path

schema_dir = Path(sys.argv[1])
facts_in = Path(sys.argv[2])
facts_out = Path(sys.argv[3])

allowed = set()
for angle in schema_dir.glob("*.angle"):
    schema_base = None
    for line in angle.read_text(errors="replace").splitlines():
        m = re.match(r"schema\s+([\w.]+)", line)
        if m:
            name = m.group(1)
            schema_base = name[:-2] if re.search(r"\.\d+$", name) else name
            continue
        m = re.match(r"predicate\s+([\w.]+)\s*:", line)
        if m and schema_base:
            allowed.add(f"{schema_base}.{m.group(1)}")

print(f"schema predicates available: {len(allowed)}")

groups = json.loads(facts_in.read_text())
kept, dropped = [], Counter()
for g in groups:
    pred = g["predicate"]
    parts = pred.split(".")
    key = ".".join(parts[:-1]) if len(parts) >= 2 else pred
    if key in allowed:
        kept.append(g)
    else:
        dropped[pred] += len(g["facts"])

facts_out.write_text(json.dumps(kept))
print(f"groups kept: {len(kept)}/{len(groups)}")
print(f"facts kept: {sum(len(g['facts']) for g in kept)}, dropped: {sum(dropped.values())}")
if dropped:
    print("dropped predicates:")
    for p, n in dropped.most_common(20):
        print(f"  {p}: {n}")