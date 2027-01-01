#!/usr/bin/env python3
"""Structural insights from SCIP document definitions and type occurrences.

Cross-file mentions are evidence of dependencies, not proof of calls or unused code.
"""

import argparse
import json
import re
import subprocess
import sys
from collections import defaultdict
from pathlib import Path

PREFIX = "scip-java maven . . "
SCOPE = ("common/src/main/kotlin/", "common/src/main/java/",
         "common/src/test/kotlin/", "common/src/test/java/")
ROOT = Path(__file__).resolve().parents[2]


def is_type(symbol):
    return symbol.startswith(PREFIX + "terrasect/") and bool(
        re.search(r"[^/]#$", symbol[len(PREFIX):])
    )


def load(index_path):
    if not index_path.exists():
        sys.exit(f"{index_path} not found — build the SCIP index first with tools/scip/index.sh")
    try:
        if index_path.suffix.lower() == ".json":
            with index_path.open() as source:
                index = json.load(source)
        else:
            result = subprocess.run(
                ["scip", "print", "--json", str(index_path)],
                check=True, stdout=subprocess.PIPE, text=True,
            )
            index = json.loads(result.stdout)
    except (OSError, subprocess.CalledProcessError, json.JSONDecodeError) as error:
        sys.exit(f"Could not read SCIP index {index_path}: {error}")

    def invalid(detail):
        sys.exit(f"Invalid SCIP index {index_path}: {detail}")

    if not isinstance(index, dict) or not isinstance(index.get("documents"), list):
        invalid("root must be an object with a documents array")
    docs = set()
    owners = defaultdict(set)
    occurrences = defaultdict(set)
    for document in index["documents"]:
        if not isinstance(document, dict) or not isinstance(document.get("relative_path"), str):
            invalid("each document must have a string relative_path")
        path = document["relative_path"]
        if not path.startswith(SCOPE) or not path.endswith((".kt", ".java")):
            continue
        for field in ("symbols", "occurrences"):
            entries = document.get(field, [])
            if not isinstance(entries, list) or any(
                not isinstance(entry, dict) or not isinstance(entry.get("symbol"), str)
                for entry in entries
            ):
                invalid(f"{path}: {field} must be an array of objects with string symbols")
        docs.add(path)
        for info in document.get("symbols", []):
            symbol = info["symbol"]
            if is_type(symbol):
                owners[symbol].add(path)
        for occurrence in document.get("occurrences", []):
            symbol = occurrence["symbol"]
            if symbol.startswith(PREFIX + "terrasect/"):
                occurrences[symbol].add(path)
    if not docs:
        invalid("no in-scope common main/test Kotlin or Java documents")
    if not owners and not any(is_type(symbol) for symbol in occurrences):
        invalid("in-scope documents contain no first-party type symbols")
    return docs, owners, occurrences


def analyze(docs, owners, occurrences):
    types = set(owners) | {symbol for symbol in occurrences if is_type(symbol)}
    fanin = defaultdict(set)
    fanout = defaultdict(set)
    dead = []
    for symbol in sorted(types):
        paths = owners.get(symbol, set())
        if len(paths) != 1:
            continue
        source = next(iter(paths))
        external = occurrences.get(symbol, set()) - {source}
        if external:
            fanin[source].update(external)
            for dependent in external:
                fanout[dependent].add(source)
        else:
            name = symbol[len(PREFIX):]
            if source.startswith("common/src/test/") or name.endswith(("#Companion#", "Mixin#")):
                continue
            if any(other != symbol and other.startswith(symbol) and paths - {source}
                   for other, paths in occurrences.items()):
                continue
            dead.append((name, sorted(occurrences.get(symbol, set()))))
    return types, fanin, fanout, dead


def coverage(docs, types, owners, fanout):
    print("scope: indexed common/src/main and common/src/test Kotlin and Java documents only; "
          "other loaders, generated sources outside this scope, and unindexed code are excluded")
    for scope in ("main", "test"):
        prefix = f"common/src/{scope}/"
        indexed = {path for path in docs if path.startswith(prefix)}
        expected = {path.relative_to(ROOT).as_posix()
                    for base in (ROOT / prefix / "kotlin", ROOT / prefix / "java")
                    for path in base.rglob("*") if path.is_file() and path.suffix in (".kt", ".java")}
        missing = expected - indexed
        print(f"documents: {len(indexed)} indexed {scope}; {len(expected)} checked-out sources, "
              f"{len(missing)} not indexed" + (" (partial coverage)" if missing else ""))
    print("coverage compares paths only; it does not verify source contents or index freshness")
    unique = sum(len(owners.get(symbol, ())) == 1 for symbol in types)
    ambiguous = sum(len(owners.get(symbol, ())) > 1 for symbol in types)
    missing = len(types) - unique - ambiguous
    edges = sum(len(deps) for deps in fanout.values())
    print(f"ownership: {unique} uniquely owned, {ambiguous} ambiguous, {missing} missing "
          f"of {len(types)} first-party type symbols; {edges} directed cross-file edges (main + test)")


def report(type_symbols, fanin, fanout, dead, top):
    print(f"analyzed {len(type_symbols)} first-party type symbols across {len(fanin)} referenced defining files")
    print("\n== hubs: most-depended-upon files (external fan-in) ==")
    for path, external in sorted(fanin.items(), key=lambda kv: (-len(kv[1]), kv[0]))[:top]:
        print(f"  {len(external):3d} files | {path}")
    print("\n== seams: highest fan-out (most dependencies) ==")
    for path, deps in sorted(fanout.items(), key=lambda kv: (-len(kv[1]), kv[0]))[:top]:
        print(f"  {len(deps):3d} deps | {path}")
    mutual = sorted({(a, b) for a, deps in fanout.items() for b in deps
                     if a in fanout.get(b, ()) and a < b})
    print(f"\n== cycles: mutual file dependencies ({len(mutual)}) ==")
    for a, b in mutual[:top]:
        print(f"  {a}\n  <-> {b}")
    print(f"\n== dead: first-party types with zero cross-file mentions ({len(dead)} candidates) ==")
    print("   (test sources, companions, mixins, and containers with referenced nested members filtered out; not proof of unused code)")
    for name, where in dead[:top]:
        print(f"  {name}  [{'self-only mentions' if where else 'no mentions'}]")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", nargs="?", default="all", choices=["hubs", "seams", "cycles", "dead", "all"])
    parser.add_argument("--index", type=Path, default=Path("index.scip"))
    parser.add_argument("--top", type=int, default=10)
    args = parser.parse_args()
    docs, owners, occurrences = load(args.index)
    types, fanin, fanout, dead = analyze(docs, owners, occurrences)
    coverage(docs, types, owners, fanout)
    if args.mode == "all":
        report(types, fanin, fanout, dead, args.top)
    elif args.mode in ("hubs", "seams"):
        data = fanin if args.mode == "hubs" else fanout
        for path, related in sorted(data.items(), key=lambda kv: (-len(kv[1]), kv[0]))[:args.top]:
            print(f"{len(related)}\t{path}")
    elif args.mode == "cycles":
        mutual = sorted({(a, b) for a, deps in fanout.items() for b in deps
                         if a in fanout.get(b, ()) and a < b})
        for a, b in mutual[:args.top]:
            print(f"{a}\t<->\t{b}")
    else:
        for name, where in dead[:args.top]:
            print(f"{name}\t{where}")


if __name__ == "__main__":
    main()
