#!/usr/bin/env python3
"""Structural insights over a converted SCIP index (tools/scip/index.sh -> scip expt-convert).

Modes: hubs (most-depended-upon files), seams (highest fan-out), cycles (mutual file
dependencies), dead (first-party types with zero external references), all.

References are mentions in documents other than the defining one: scip-java does not
populate occurrence roles, so role-based definition/reference separation is unavailable.
"""

import argparse
import re
import sqlite3
import sys
from collections import defaultdict
from pathlib import Path

PREFIX = "scip-java maven . . "
MAIN_KOTLIN = "common/src/main/kotlin/"
MAIN_JAVA = "common/src/main/java/"
TEST_KOTLIN = "common/src/test/kotlin/"
TEST_JAVA = "common/src/test/java/"


def load(db_path):
    if not db_path.exists():
        sys.exit(f"{db_path} not found — build it first:\n  docker compose run --rm scip-java\n  scip expt-convert index.scip --output {db_path}")
    db = sqlite3.connect(db_path)
    docs = {row[0] for row in db.execute("SELECT relative_path FROM documents")}
    symbols = {row[0]: row[1] for row in db.execute("SELECT id, symbol FROM global_symbols")}
    edges = defaultdict(set)
    for symbol_id, doc in db.execute(
        "SELECT m.symbol_id, d.relative_path FROM mentions m"
        " JOIN chunks c ON c.id = m.chunk_id JOIN documents d ON d.id = c.document_id"
    ):
        edges[symbol_id].add(doc)
    return docs, symbols, edges


def defining_path(symbol, docs):
    descriptor = symbol[len(PREFIX):].split("#")[0]
    if not descriptor:
        return None
    for base in (MAIN_KOTLIN, TEST_KOTLIN):
        for ext in (".kt", ".java"):
            candidate = base + descriptor + ext
            if candidate in docs:
                return candidate
    for base in (MAIN_JAVA, TEST_JAVA):
        candidate = base + descriptor + ".java"
        if candidate in docs:
            return candidate
    return None


def analyze(docs, symbols, edges):
    type_symbols = {
        sid: sym
        for sid, sym in symbols.items()
        if sym.startswith(PREFIX + "terrasect/") and re.search(r"[^/]#$", sym[len(PREFIX):])
    }
    fanin = defaultdict(set)
    fanout = defaultdict(set)
    dead = []
    for sid, sym in type_symbols.items():
        source = defining_path(sym, docs)
        if not source:
            continue
        external = edges.get(sid, set()) - {source}
        if external:
            fanin[source] |= external
            for target in external:
                fanout[target].add(source)
        else:
            name = sym[len(PREFIX):]
            if source.startswith("common/src/test/"):
                continue
            if name.endswith("#Companion#") or name.endswith("Mixin#"):
                # Companions are never referenced by name; mixins are referenced
                # through annotation strings and resources, invisible to SCIP.
                continue
            nested_used = any(
                other != sym
                and other.startswith(sym)
                and edges.get(oid) - {source}
                for oid, other in symbols.items()
            )
            if nested_used:
                continue
            dead.append((name, sorted(edges.get(sid, set()))))
    return type_symbols, fanin, fanout, dead


def report(type_symbols, fanin, fanout, dead, top):
    print(f"analyzed {len(type_symbols)} first-party type symbols across {len(fanin)} defining files")

    print(f"\n== hubs: most-depended-upon files (external fan-in) ==")
    for path, external in sorted(fanin.items(), key=lambda kv: -len(kv[1]))[:top]:
        print(f"  {len(external):3d} files | {path}")

    print(f"\n== seams: highest fan-out (most dependencies) ==")
    for path, deps in sorted(fanout.items(), key=lambda kv: -len(kv[1]))[:top]:
        print(f"  {len(deps):3d} deps | {path}")

    mutual = sorted(
        {(a, b) for a, deps in fanout.items() for b in deps if a in fanout.get(b, ()) and a < b}
    )
    print(f"\n== cycles: mutual file dependencies ({len(mutual)}) ==")
    for a, b in mutual[:top]:
        print(f"  {a}\n  <-> {b}")

    print(f"\n== dead: first-party types with zero external references ({len(dead)} candidates) ==")
    print("   (test sources, companions, mixins, and containers with referenced nested members filtered out)")
    for name, where in dead[:top]:
        tag = "self-only mentions" if where else "no mentions"
        print(f"  {name}  [{tag}]")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", nargs="?", default="all", choices=["hubs", "seams", "cycles", "dead", "all"])
    parser.add_argument("--db", type=Path, default=Path("index.db"))
    parser.add_argument("--top", type=int, default=10)
    args = parser.parse_args()

    docs, symbols, edges = load(args.db)
    type_symbols, fanin, fanout, dead = analyze(docs, symbols, edges)

    if args.mode == "all":
        report(type_symbols, fanin, fanout, dead, args.top)
    elif args.mode == "hubs":
        for path, external in sorted(fanin.items(), key=lambda kv: -len(kv[1]))[: args.top]:
            print(f"{len(external)}\t{path}")
    elif args.mode == "seams":
        for path, deps in sorted(fanout.items(), key=lambda kv: -len(kv[1]))[: args.top]:
            print(f"{len(deps)}\t{path}")
    elif args.mode == "cycles":
        mutual = sorted(
            {(a, b) for a, deps in fanout.items() for b in deps if a in fanout.get(b, ()) and a < b}
        )
        for a, b in mutual[: args.top]:
            print(f"{a}\t<->\t{b}")
    elif args.mode == "dead":
        for name, where in dead[: args.top]:
            print(f"{name}\t{where}")


if __name__ == "__main__":
    main()