#!/usr/bin/env python3
"""Exploratory graph summaries over a SCIP index (stdlib only).

- cycles:   SCCs + bounded greedy intra-SCC edge suggestions
- layers:   longest-path tiers of the SCC condensation DAG
- clusters: label propagation + modularity, exploratory communities
- hubs:     fan-in concentration (facade/split candidates)

Graph: first-party MAIN sources only (common/src/main/**). Edge A->B means
"A mentions a type symbol defined in B". Blast radii count all dependents
(including tests) from the full index.

Usage: python3 tools/scip/shape.py [all|cycles|layers|clusters|hubs] [--index PATH] [--top N]
"""

import argparse
import sys
from collections import Counter, defaultdict
from pathlib import Path

from insights import analyze, coverage, load

MAIN = "common/src/main/"


def package_of(path):
    parts = path.split("/")
    if "terrasect" in parts:
        rest = parts[parts.index("terrasect") + 1:-1]
        return "/".join(rest) if rest else "(root)"
    return "(other)"


def build_graph(fanout, fanin, paths=()):
    deps = {
        f: {d for d in ds if d.startswith(MAIN)}
        for f, ds in fanout.items()
        if f.startswith(MAIN)
    }
    nodes = set(paths) | {f for f, ds in deps.items() if ds} | {d for ds in deps.values() for d in ds}
    rdeps = defaultdict(set)
    for f, ds in deps.items():
        for d in ds:
            rdeps[d].add(f)
    return nodes, deps, rdeps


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


def fas_order(nodes, adj):
    """Greedy feedback-arc approximation (sink-peeling + max-degree seeds).

    Returns (order, backward) where order runs foundational-first and
    backward = edges (a, b) with pos(a) < pos(b): a sits below b yet depends
    on it — the edge to move, invert, or break.
    """
    remaining = set(nodes)
    order = []
    while remaining:
        peeled = True
        while peeled:
            peeled = False
            for v in sorted(remaining):
                if not (adj.get(v, frozenset()) & remaining):
                    order.append(v)
                    remaining.discard(v)
                    peeled = True
                    break
        if not remaining:
            break
        indeg = {v: sum(1 for u in remaining if v in adj.get(u, frozenset())) for v in remaining}
        seed = max(
            remaining, key=lambda v: (len(adj.get(v, frozenset()) & remaining) - indeg[v], v)
        )
        order.append(seed)
        remaining.discard(seed)
    pos = {v: i for i, v in enumerate(order)}
    backward = sorted(
        (a, b) for a in nodes for b in adj.get(a, ()) if b in pos and pos[a] <= pos[b]
    )
    return order, backward


def intra_scc_suggestions(components, adj):
    """Return deterministic heuristic edge suggestions, restricted to SCCs."""
    suggestions = set()
    for comp in components:
        members = set(comp)
        induced = {v: set(adj.get(v, ())) & members for v in comp}
        _, backward = fas_order(members, induced)
        suggestions.update(backward)
    return sorted(suggestions)


def layering(nodes, adj, components):
    """Layer the SCC condensation DAG, preserving every inter-SCC edge."""
    assigned = {v for comp in components for v in comp}
    components = sorted([*components, *[[v] for v in sorted(nodes - assigned)]], key=lambda c: c[0])
    component_of = {v: i for i, comp in enumerate(components) for v in comp}
    successors = {i: set() for i in range(len(components))}
    for a in nodes:
        for b in adj.get(a, ()):
            ca, cb = component_of[a], component_of[b]
            if ca != cb:
                successors[ca].add(cb)
    layers = {}

    def depth(component):
        if component not in layers:
            children = successors[component]
            layers[component] = 0 if not children else 1 + max(depth(c) for c in children)
        return layers[component]

    for i in range(len(components)):
        depth(i)
    return {v: layers[component_of[v]] for v in nodes}


def communities(nodes, undirected):
    label = {v: i for i, v in enumerate(sorted(nodes))}
    for _ in range(30):
        changed = False
        for v in sorted(nodes):
            nbrs = undirected.get(v)
            if not nbrs:
                continue
            counts = Counter(label[u] for u in sorted(nbrs))
            top, top_n = counts.most_common(1)[0]
            if top_n > counts.get(label[v], 0) and top != label[v]:
                label[v] = top
                changed = True
        if not changed:
            break
    groups = defaultdict(list)
    for v, lab in label.items():
        groups[lab].append(v)
    return [sorted(g) for g in groups.values() if len(g) > 1], label


def modularity(nodes, undirected, label):
    edges = sum(len(s) for s in undirected.values()) // 2
    if not edges:
        return 0.0
    degree = {v: len(undirected.get(v, ())) for v in nodes}
    internal = Counter()
    for v in nodes:
        for u in undirected.get(v, ()):
            if label[v] == label[u]:
                internal[label[v]] += 1
    q = 0.0
    for lab in sorted(set(label.values())):
        deg_sum = sum(degree[v] for v in nodes if label[v] == lab)
        q += internal[lab] / (2 * edges) - (deg_sum / (2 * edges)) ** 2
    return q


def report(args):
    docs, owners, occurrences = load(args.index)
    types, fanin, fanout, _ = analyze(docs, owners, occurrences)
    coverage(docs, types, owners, fanout)
    main_paths = {path for path in docs if path.startswith(MAIN)}
    nodes, deps, rdeps = build_graph(fanout, fanin, main_paths)
    if not nodes:
        sys.exit("no first-party main-source dependency graph found in " + str(args.index))

    linked = {a for a, ds in deps.items() if ds} | {b for ds in deps.values() for b in ds}
    print(f"main graph: {len(nodes)} indexed source files ({len(nodes - linked)} isolated); "
          f"{sum(len(ds) for ds in deps.values())} directed cross-file edges; test files excluded")

    undirected = defaultdict(set)
    for a, ds in deps.items():
        for b in ds:
            undirected[a].add(b)
            undirected[b].add(a)

    components = sccs(nodes, deps)
    cycle_set = set(intra_scc_suggestions(components, deps))
    scc_of = {v: i for i, comp in enumerate(components) for v in comp}
    layers = layering(nodes, deps, components)
    comps, label = communities(nodes, undirected)
    q = modularity(nodes, undirected, label)

    def blast(f):
        return len(fanin.get(f, ()))

    def short(f):
        return f.removeprefix("common/src/main/kotlin/terrasect/").removeprefix(
            "common/src/main/java/terrasect/"
        )

    if args.mode in ("all", "cycles"):
        print(f"== cycles: {len(components)} cyclic component(s); {len(cycle_set)} heuristic intra-component suggestion(s) ==")
        for i, comp in enumerate(components):
            names = ", ".join(short(c) for c in comp)
            print(f"  component {i} {{{names}}}")
            cuts = sorted(
                ((a, b) for a, b in cycle_set if scc_of[a] == i),
                key=lambda e: (-(blast(e[0]) + blast(e[1])), e),
            )
            for a, b in cuts[: args.top]:
                print(
                    f"    suggestion: {short(a)} -> {short(b)}   "
                    f"(blast: {blast(a)} dependents on {short(a)}, {blast(b)} on {short(b)})"
                )
        print("  reading: heuristic intra-component suggestions only; inspect source semantics before changing dependencies")

    if args.mode in ("all", "layers"):
        tiers = defaultdict(list)
        for v, l in layers.items():
            tiers[l].append(v)
        print(f"\n== layers: {len(tiers)}-level SCC condensation hierarchy ==")
        for level in sorted(tiers):
            members = sorted(tiers[level])
            shown = ", ".join(short(m) for m in members[:6])
            more = f" (+{len(members) - 6})" if len(members) > 6 else ""
            print(f"  L{level}: {shown}{more}")
        print("  all cross-component dependencies are preserved and point to a lower tier")

    if args.mode in ("all", "clusters"):
        print(f"\n== clusters: modularity Q={q:.3f}, {len(comps)} community(ies) ==")
        pkg_split = defaultdict(set)
        for i, comp in enumerate(comps):
            pkgs = Counter(package_of(f) for f in comp)
            if len(pkgs) > 1:
                detail = ", ".join(f"{p}x{n}" for p, n in pkgs.most_common())
                print(f"  exploratory community across packages: {detail}  (files: {len(comp)})")
            for p in pkgs:
                pkg_split[p].add(i)
        splits = [
            (p, cs)
            for p, cs in sorted(pkg_split.items(), key=lambda kv: (-len(kv[1]), kv[0]))
            if len(cs) > 1
        ]
        for pkg, cs in splits[:6]:
            print(f"  package '{pkg}' spans {len(cs)} exploratory communities")
        if len(splits) > 6:
            print(f"  (+{len(splits) - 6} more split packages)")

    if args.mode in ("all", "hubs"):
        print("\n== hubs: fan-in concentration (facade/split candidates) ==")
        for f, external in sorted(fanin.items(), key=lambda kv: (-len(kv[1]), kv[0]))[: args.top]:
            if not f.startswith(MAIN):
                continue
            print(f"  {len(external):3d} dependents | {short(f)}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "mode", nargs="?", default="all", choices=["all", "cycles", "layers", "clusters", "hubs"]
    )
    parser.add_argument("--index", type=Path, default=Path("index.scip"))
    parser.add_argument("--top", type=int, default=10)
    report(parser.parse_args())


if __name__ == "__main__":
    main()
