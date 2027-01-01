#!/usr/bin/env python3
"""Cyclic file dependency components from SCIP type mentions (main sources only).

A -> B means A mentions a type defined in B. These cycles do not imply recursion
or prescribe which dependencies to remove.
"""

import argparse
import sys
from pathlib import Path

from insights import analyze, coverage, load

MAIN = "common/src/main/"


def build_graph(fanout, paths=()):
    deps = {f: {d for d in ds if d.startswith(MAIN)}
            for f, ds in fanout.items() if f.startswith(MAIN)}
    nodes = set(paths) | {f for f, ds in deps.items() if ds} | {d for ds in deps.values() for d in ds}
    return nodes, deps


def sccs(nodes, adj):
    counter = [0]
    stack, index, lowlink, on_stack, result = [], {}, {}, {}, []

    def connect(v):
        index[v] = lowlink[v] = counter[0]
        counter[0] += 1
        stack.append(v)
        on_stack[v] = True
        for w in sorted(adj.get(v, frozenset())):
            if w not in index:
                connect(w)
                lowlink[v] = min(lowlink[v], lowlink[w])
            elif on_stack.get(w):
                lowlink[v] = min(lowlink[v], index[w])
        if lowlink[v] == index[v]:
            comp = []
            while True:
                w = stack.pop()
                on_stack[w] = False
                comp.append(w)
                if w == v:
                    break
            if len(comp) > 1 or v in adj.get(v, ()):
                result.append(sorted(comp))

    sys.setrecursionlimit(10000)
    for v in sorted(nodes):
        if v not in index:
            connect(v)
    result.sort(key=lambda c: c[0])
    return result


def report(args):
    docs, owners, occurrences = load(args.index)
    types, _, fanout, _ = analyze(docs, owners, occurrences)
    coverage(docs, types, owners, fanout)
    nodes, deps = build_graph(fanout, {p for p in docs if p.startswith(MAIN)})
    if not nodes:
        sys.exit("no first-party main-source dependency graph found in " + str(args.index))
    linked = {a for a, ds in deps.items() if ds} | {b for ds in deps.values() for b in ds}
    print(f"main graph: {len(nodes)} indexed source files ({len(nodes - linked)} isolated); "
          f"{sum(len(ds) for ds in deps.values())} directed cross-file edges; test files excluded")
    components = sccs(nodes, deps)
    print(f"== cycles: {len(components)} cyclic component(s) ==")
    for i, comp in enumerate(components):
        members = set(comp)
        edges = sorted((a, b) for a in comp for b in deps.get(a, ()) if b in members)
        print(f"  component {i} {{{', '.join(comp)}}}; {len(edges)} internal edges")
        for a, b in edges[:args.top]:
            print(f"    {a} -> {b}")
        if len(edges) > args.top:
            print(f"    ({len(edges) - args.top} additional edges not shown)")
    print("  type mentions only; inspect exact references before changing dependencies")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", nargs="?", default="cycles", choices=["cycles"])
    parser.add_argument("--index", type=Path, default=Path("index.scip"))
    parser.add_argument("--top", type=int, default=10, help="maximum internal edges shown per component")
    args = parser.parse_args()
    if args.top < 1:
        parser.error("--top must be positive")
    report(args)


if __name__ == "__main__":
    main()
