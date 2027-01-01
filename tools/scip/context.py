#!/usr/bin/env python3
"""Bounded context from a SCIP index; references are not calls."""
import argparse
import json
import math
from collections import defaultdict
from pathlib import Path, PurePosixPath
import re
import subprocess
import sys

import insights

ROOT = insights.ROOT
PREFIX = insights.PREFIX + "terrasect/"
ROOTS = {"M": "common/src/main/kotlin/terrasect/", "J": "common/src/main/java/terrasect/",
         "T": "common/src/test/kotlin/terrasect/", "U": "common/src/test/java/terrasect/"}


def short(path):
    return next((key + "/" + path[len(root):] for key, root in ROOTS.items() if path.startswith(root)), path)


def span(typed, enclosing=False):
    if not isinstance(typed, dict):
        return None
    suffix = "EnclosingRange" if enclosing else "Range"
    single, multi = typed.get("SingleLine" + suffix), typed.get("MultiLine" + suffix)
    if isinstance(single, dict):
        start = (single.get("line", 0), single.get("start_character", 0))
        end = (start[0], single.get("end_character", 0))
    elif isinstance(multi, dict):
        start = (multi.get("start_line", 0), multi.get("start_character", 0))
        end = (multi.get("end_line", 0), multi.get("end_character", 0))
    else:
        return None
    if any(type(n) is not int or n < 0 for n in (*start, *end)) or end <= start:
        return None
    return start, end


def valid_in_text(extent, document):
    text = document.get("text")
    if not extent or not isinstance(text, str) or not text:
        return bool(extent)
    lines = text.split("\n")
    return all(line < len(lines) for line, _ in extent)


def label(symbol):
    tail = symbol[len(insights.PREFIX):].rstrip("#.")
    return re.sub(r"\([^)]*\)", "", tail).replace("/", ".").replace("#", ".").replace("`", "")


def freshness(document):
    try:
        current = (ROOT / document["relative_path"]).read_bytes()
    except FileNotFoundError:
        return "missing"
    except OSError:
        return "unknown"
    indexed = document.get("text")
    if not isinstance(indexed, str) or not indexed:
        return "unknown"
    return "current" if current == indexed.encode("utf-8") else "changed"


def query(data, docs, seeds, top, depth):
    documents = [d for d in data["documents"] if d["relative_path"] in docs]
    by_path = {d["relative_path"]: d for d in documents}
    owners, infos, counts = defaultdict(set), {}, defaultdict(int)
    for d in documents:
        for info in d.get("symbols", []):
            s = info["symbol"]
            if s.startswith(PREFIX):
                owners[s].add(d["relative_path"])
                counts[s] += 1
                infos[s] = info
    labels = defaultdict(int)
    for symbol in owners:
        labels[label(symbol)] += 1

    def display(symbol):
        return symbol if labels[label(symbol)] > 1 else label(symbol)

    chosen, paths = set(), set()
    resolved = 0
    for seed in seeds:
        if seed in docs:
            paths.add(seed)
            chosen.update(s for s, ps in owners.items() if ps == {seed} and counts[s] == 1)
            resolved += 1
            print(f"seed path: {short(seed)} [{freshness(by_path[seed])}]")
            continue
        candidates = []
        for s in owners:
            qualified = label(s)
            if seed == s or (infos[s].get("kind") not in (9, 37) and
                             (seed == qualified or qualified.endswith('.' + seed))):
                candidates.append(s)
        if len(candidates) != 1 or len(owners[candidates[0]]) != 1 or counts[candidates[0]] != 1:
            if not candidates:
                print(f"unknown seed: {seed}")
            else:
                print(f"ambiguous seed: {seed}")
                for s in sorted(candidates)[:12]:
                    print(f"  {s}  {', '.join(sorted(owners[s]))}")
                if len(candidates) > 12:
                    print(f"  ... {len(candidates) - 12} more")
            continue
        s = candidates[0]
        path = next(iter(owners[s]))
        chosen.add(s)
        if s.endswith("#"):
            chosen.update(t for t in owners if t.startswith(s) and owners[t] == owners[s] and counts[t] == 1)
        paths.add(path)
        resolved += 1
        definitions = [span(o.get("TypedRange")) for o in by_path[path].get("occurrences", [])
                       if o["symbol"] == s and o.get("symbol_roles", 0) & 1]
        definitions = [r for r in definitions if valid_in_text(r, by_path[path])]
        line = f":{definitions[0][0][0] + 1}" if len(definitions) == 1 else ""
        print(f"seed: {display(s)} {short(path)}{line} [{freshness(by_path[path])}]")
    print(f"resolved {resolved}/{len(seeds)} seeds")
    if not resolved:
        return False

    edges = set()
    for d in documents:
        path = d["relative_path"]
        definitions = []
        for o in d.get("occurrences", []):
            s = o["symbol"]
            extent = span(o.get("TypedEnclosingRange"), True)
            if o.get("symbol_roles", 0) & 1 and valid_in_text(extent, d) and owners.get(s) == {path} and counts[s] == 1:
                definitions.append((extent, s))
        indexed_text = d.get("text")
        lines = indexed_text.splitlines() if isinstance(indexed_text, str) else []
        for o in d.get("occurrences", []):
            s = o["symbol"]
            occurrence = span(o.get("TypedRange"))
            if not valid_in_text(occurrence, d) or o.get("symbol_roles", 0) & 1 or len(owners.get(s, ())) != 1 or counts[s] != 1:
                continue
            p = occurrence[0]
            target = next(iter(owners[s]))
            if target == path or (p[0] < len(lines) and lines[p[0]].lstrip().startswith("import ")):
                continue
            scopes = [(b[0][0], b[0][1], -b[1][0], -b[1][1], sym)
                      for b, sym in definitions if b[0] <= p < b[1]]
            origin = max(scopes)[-1] if scopes else ""
            edges.add((path, target, s, origin, p[0] + 1))
    incoming, outgoing = defaultdict(list), defaultdict(list)
    for edge in sorted(edges):
        incoming[edge[2]].append(edge)
        if edge[3]:
            outgoing[edge[3]].append(edge)
    best, frontier = {}, {}

    def add(edge, weight, hop, direction, bridge=None):
        src, dst, symbol, _, line = edge
        other = src if direction == "incoming" else dst
        if other in paths:
            return
        score = weight / (1 + math.log2(1 + len({e[0] for e in incoming[symbol]})))
        evidence = (hop, direction, src, line, symbol, dst, bridge or ("", "", 0))
        if other not in best or (hop, -score, evidence) < (best[other][1][0], -best[other][0], best[other][1]):
            best[other] = (score, evidence)

    for s in sorted(chosen):
        for edge in incoming[s]:
            add(edge, 12, 1, "incoming")
            if edge[3]:
                frontier.setdefault(edge[3], (edge[0], edge[2], edge[4]))
        for edge in outgoing[s]:
            add(edge, 9, 1, "outgoing")
            frontier.setdefault(edge[2], (edge[0], edge[2], edge[4]))
    if depth == 2:
        candidates = sorted(frontier.keys() - chosen, key=lambda s: (len(incoming[s]) + len(outgoing[s]), s))
        ordered = candidates[:40]
        omitted_edges = sum(max(0, len(incoming[s]) - 30) + max(0, len(outgoing[s]) - 30) for s in ordered)
        print(f"second hop: {len(ordered)}/{len(candidates)} frontier symbols explored; {omitted_edges} references omitted by per-direction limit")
        if len(ordered) < len(candidates) or omitted_edges:
            print("second hop truncated; widen/page lexical search or use Crux to investigate omissions")
        for s in ordered:
            for edge in incoming[s][:30]:
                add(edge, 3, 2, "incoming", frontier[s])
            for edge in outgoing[s][:30]:
                add(edge, 3, 2, "outgoing", frontier[s])
    print(f"files: showing {min(top, len(best))}/{len(best)} candidates")
    if len(best) > top:
        print("file list truncated; increase --top or widen/page lexical search or use Crux")
    print("files (static references, not verified invocations; lines are indexed):")
    for path in sorted(best, key=lambda p: (best[p][1][0], -best[p][0], p))[:top]:
        score, (hop, direction, src, line, symbol, dst, bridge) = best[path]
        source = f":{line}" if src == path else f"{short(src)}:{line} [{freshness(by_path[src])}]"
        via = f"; via {short(bridge[0])}:{bridge[2]} [{freshness(by_path[bridge[0]])}] {display(bridge[1])}" if hop == 2 else ""
        print(f"  {short(path)} [{freshness(by_path[path])}] | {score:.2f} {hop}-hop {direction} {source} {display(symbol)}{via}")
    return True


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("seeds", nargs="+", help="names, qualified names, full SCIP IDs, or indexed paths")
    parser.add_argument("--index", type=Path, default=Path("index.scip"))
    parser.add_argument("--top", type=int, choices=range(1, 13), default=8, help="maximum related files (1–12)")
    parser.add_argument("--depth", type=int, choices=(1, 2), default=1)
    args = parser.parse_args()
    if len(args.seeds) > 5:
        parser.error("at most five seeds")
    try:
        if args.index.suffix.lower() == ".json":
            data = json.loads(args.index.read_text())
        else:
            data = json.loads(subprocess.check_output(["scip", "print", "--json", str(args.index)], text=True))
        if not isinstance(data, dict) or not isinstance(data.get("documents"), list):
            raise ValueError("expected a documents array")
        seen = set()
        for d in data["documents"]:
            if not isinstance(d, dict) or not isinstance(d.get("relative_path"), str):
                raise ValueError("invalid document")
            path = d["relative_path"]
            parts = path.split("/")
            if (not path or "\\" in path or any(part in ("", ".", "..") for part in parts)
                    or PurePosixPath(path).is_absolute() or "\x00" in path
                    or not (ROOT / path).resolve().is_relative_to(ROOT.resolve())):
                raise ValueError(f"unsafe document path: {path!r}")
            if path in seen:
                raise ValueError(f"duplicate document path: {path!r}")
            seen.add(path)
            if "text" in d and not isinstance(d["text"], str):
                raise ValueError(f"invalid text in {path}")
            for field in ("symbols", "occurrences"):
                entries = d.get(field, [])
                if not isinstance(entries, list) or any(not isinstance(e, dict) or not isinstance(e.get("symbol"), str) for e in entries):
                    raise ValueError(f"invalid {field} in {d['relative_path']}")
                if field == "occurrences" and any(type(e.get("symbol_roles", 0)) is not int or e.get("symbol_roles", 0) < 0 for e in entries):
                    raise ValueError(f"invalid symbol_roles in {path}")
                if field == "symbols" and any("kind" in e and type(e["kind"]) is not int for e in entries):
                    raise ValueError(f"invalid kind in {path}")
        docs = {d["relative_path"] for d in data["documents"] if d["relative_path"].startswith(insights.SCOPE)
                and d["relative_path"].endswith((".kt", ".java"))}
        if not docs:
            raise ValueError("no in-scope common documents")
    except (OSError, ValueError, UnicodeError, subprocess.CalledProcessError) as error:
        sys.exit(f"Could not read SCIP index {args.index}: {error}")
    print("PROTOTYPE: optional cross-file impact aid; common main/test only; no E2E index coverage. Absence is not proof.")
    for part in ("main", "test"):
        prefix = f"common/src/{part}/"
        expected = {p.relative_to(ROOT).as_posix() for base in (ROOT / prefix / 'kotlin', ROOT / prefix / 'java')
                    for p in base.rglob('*') if p.is_file() and p.suffix in ('.kt', '.java')}
        indexed = {p for p in docs if p.startswith(prefix)}
        print(f"coverage {part}: {len(indexed)} indexed, {len(expected)} checked out, {len(expected - indexed)} missing" +
              (" — partial index" if expected - indexed else ""))
    print("roots: " + "; ".join(f"{k}= {v}" for k, v in ROOTS.items()))
    print("freshness: current/changed compare indexed text; missing checkout; unknown means no comparable text. Imports filtered only with indexed text.")
    if not query(data, docs, args.seeds, args.top, args.depth):
        sys.exit(1)


if __name__ == '__main__':
    main()
