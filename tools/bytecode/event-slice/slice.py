#!/usr/bin/env python3
import argparse
from collections import deque
import json
import re
import sys

KINDS = ('normal', 'exception', 'exceptional-exit', 'normal-exit')


def graph(data, patterns, max_anchors):
    if not isinstance(data, dict) or not isinstance(data.get('blocks'), list) or not isinstance(data.get('edges'), list):
        raise ValueError('expected an object with blocks and edges arrays')
    if not 1 <= len(data['blocks']) <= 5000 or len(data['edges']) > 30000:
        raise ValueError('graph limit: 1..5000 blocks and at most 30000 edges')
    nodes = {}
    for block in data['blocks']:
        if not isinstance(block, dict) or type(block.get('id')) is not int or not isinstance(block.get('events'), list) or not all(isinstance(e, str) for e in block['events']):
            raise ValueError('each block needs an integer id and an array of event strings')
        if block['id'] in nodes:
            raise ValueError('duplicate block id: {}'.format(block['id']))
        nodes[block['id']] = block['events']
    entry, end = data.get('entry'), data.get('virtualExit')
    if type(entry) is not int or entry not in nodes or type(end) is not int or end in nodes:
        raise ValueError('entry must be a block and virtualExit must be a distinct synthetic integer id')
    nodes[end] = []
    adjacency = {n: [] for n in nodes}
    for edge in data['edges']:
        if not isinstance(edge, dict) or type(edge.get('from')) is not int or type(edge.get('to')) is not int or edge['from'] not in nodes or edge['to'] not in nodes:
            raise ValueError('edge has invalid or unknown endpoints')
        kind = edge.get('kind')
        if kind not in KINDS:
            raise ValueError('unknown edge kind: {!r}'.format(kind))
        if edge['from'] == end or (edge['to'] == end) != (kind in ('normal-exit', 'exceptional-exit')):
            raise ValueError('exit edges must end at virtualExit, which has no outgoing edges')
        adjacency[edge['from']].append((edge['to'], kind))
    for edges in adjacency.values():
        edges.sort()
    anchors = {entry, end}
    for pattern in patterns:
        matched = {n for n, events in nodes.items() if any(pattern.search(e) for e in events)}
        if not matched:
            raise ValueError('anchor regex matched no events: {}'.format(pattern.pattern))
        anchors.update(matched)
    if len(anchors) > max_anchors:
        raise ValueError('anchor limit exceeded: {} > {}'.format(len(anchors), max_anchors))
    return nodes, adjacency, anchors, entry, end


def cycles(adjacency, anchors):
    remaining = set(adjacency) - anchors
    seen, order = set(), []
    for start in sorted(remaining):
        if start in seen:
            continue
        seen.add(start)
        stack = [(start, iter(n for n, _ in adjacency[start] if n in remaining))]
        while stack:
            node, it = stack[-1]
            nxt = next(it, None)
            if nxt is None:
                order.append(node)
                stack.pop()
            elif nxt not in seen:
                seen.add(nxt)
                stack.append((nxt, iter(n for n, _ in adjacency[nxt] if n in remaining)))
    reverse = {n: [] for n in remaining}
    for node in remaining:
        for nxt, _ in adjacency[node]:
            if nxt in remaining:
                reverse[nxt].append(node)
    seen.clear()
    result = []
    for start in reversed(order):
        if start in seen:
            continue
        seen.add(start)
        stack, component = [start], []
        while stack:
            node = stack.pop()
            component.append(node)
            for nxt in reverse[node]:
                if nxt not in seen:
                    seen.add(nxt)
                    stack.append(nxt)
        if len(component) > 1 or any(n == start for n, _ in adjacency[start]):
            result.append(sorted(component))
    return sorted(result)


HARD_LIMITS = {'max_anchors': 128, 'max_states': 500000,
               'max_summaries': 1000, 'max_witness_edges': 20000}


def slice_graph(data, patterns, max_anchors=30, max_states=100000,
                max_summaries=100, max_witness_edges=5000):
    limits = dict(max_anchors=max_anchors, max_states=max_states,
                  max_summaries=max_summaries, max_witness_edges=max_witness_edges)
    for name, value in limits.items():
        if type(value) is not int or not 1 <= value <= HARD_LIMITS[name]:
            raise ValueError('{} must be between 1 and {}'.format(name, HARD_LIMITS[name]))
    nodes, adjacency, anchors, entry, end = graph(data, patterns, max_anchors)
    # New Cfg exports include the exact opcode byte offset for each ASM node.
    # Preserve its provenance on retained events without rewriting regex anchors
    # or inventing a unique instruction for collapsed block-level edge witnesses.
    event_bci = {}
    if 'instructionBci' in data:
        offsets = data['instructionBci']
        if not isinstance(offsets, list) or not offsets or any(
                value is not None and (type(value) is not int or not 0 <= value <= 65534)
                for value in offsets):
            raise ValueError('invalid instructionBci array')
        real = [value for value in offsets if value is not None]
        if not real or real[0] != 0 or any(a >= b for a, b in zip(real, real[1:])):
            raise ValueError('instructionBci must contain increasing opcode offsets from zero')
        seen_event_nodes = set()
        for node, events in nodes.items():
            mapped = {}
            for event in events:
                match = re.match(r'^(0|[1-9][0-9]*): ', event)
                if not match:
                    raise ValueError('instructionBci requires indexed event strings')
                key = match[1]
                index = int(key)
                if index >= len(offsets) or offsets[index] is None or index in seen_event_nodes:
                    raise ValueError('invalid indexed event in instructionBci array')
                seen_event_nodes.add(index)
                mapped[key] = offsets[index]
            event_bci[node] = mapped
    summaries, explored, witness_edges = [], 0, 0
    truncation = None
    for source in sorted(anchors):
        if explored >= max_states:
            truncation = {'limit': 'max_states', 'source': source}
            break
        initial = (source, 0)
        queue = deque([initial])
        previous = {initial: None}
        explored += 1
        found = {}
        while queue and truncation is None:
            node, mask = queue.popleft()
            for nxt, kind in adjacency[node]:
                newmask = mask | (1 << KINDS.index(kind))
                state = (nxt, newmask)
                if nxt in anchors:
                    if state in found:
                        continue
                    if len(summaries) + len(found) >= max_summaries:
                        truncation = {'limit': 'max_summaries', 'source': source}
                        break
                    length, cursor = 1, (node, mask)
                    while previous[cursor] is not None:
                        cursor = previous[cursor][0]
                        length += 1
                    if witness_edges + length > max_witness_edges:
                        truncation = {'limit': 'max_witness_edges', 'source': source}
                        break
                    path = [(node, kind, nxt)]
                    cursor = (node, mask)
                    while previous[cursor] is not None:
                        prior, edge_kind = previous[cursor]
                        path.append((prior[0], edge_kind, cursor[0]))
                        cursor = prior
                    found[state] = list(reversed(path))
                    witness_edges += length
                elif state not in previous:
                    if explored >= max_states:
                        truncation = {'limit': 'max_states', 'source': source}
                        break
                    previous[state] = ((node, mask), kind)
                    explored += 1
                    queue.append(state)
        for (target, mask), path in sorted(found.items()):
            summaries.append({'from': source, 'to': target,
                              'kinds': [kind for i, kind in enumerate(KINDS) if mask & (1 << i)],
                              'witness': [{'from': a, 'kind': kind, 'to': b} for a, kind, b in path]})
        if truncation:
            break
    limits.update(max_blocks=5000, max_edges=30000)
    return {'method': data.get('method'), 'original_blocks': len(nodes) - 1,
            'anchors': [{'id': n, 'events': nodes[n],
                         **({'eventBci': event_bci[n]} if n in event_bci else {})}
                        for n in sorted(anchors)],
            'entry': entry, 'virtualExit': end, 'summaries': summaries,
            'collapsed_cycles': cycles(adjacency, anchors), 'complete': truncation is None,
            'truncation': truncation, 'explored_states': explored,
            'witness_edges': witness_edges, 'limits': limits}


def bounded(name):
    def parse(value):
        try:
            number = int(value)
        except ValueError:
            raise argparse.ArgumentTypeError('must be an integer')
        if not 1 <= number <= HARD_LIMITS[name]:
            raise argparse.ArgumentTypeError('must be between 1 and {}'.format(HARD_LIMITS[name]))
        return number
    return parse


def main():
    parser = argparse.ArgumentParser(description='Summarize a Cfg JSON graph between event anchors.')
    parser.add_argument('graph')
    parser.add_argument('--anchor', action='append', required=True, help='event regex; repeat for each required match')
    parser.add_argument('--json', action='store_true', help='emit machine-readable output')
    parser.add_argument('--max-anchors', type=bounded('max_anchors'), default=30)
    parser.add_argument('--max-states', type=bounded('max_states'), default=100000)
    parser.add_argument('--max-summaries', type=bounded('max_summaries'), default=100)
    parser.add_argument('--max-witness-edges', type=bounded('max_witness_edges'), default=5000)
    args = parser.parse_args()
    try:
        with open(args.graph, encoding='utf-8') as f:
            data = json.load(f)
        result = slice_graph(data, [re.compile(p) for p in args.anchor], args.max_anchors, args.max_states, args.max_summaries, args.max_witness_edges)
    except (OSError, ValueError, TypeError, re.error) as exc:
        parser.exit(2, 'error: {}\n'.format(exc))
    if args.json:
        print(json.dumps(result, indent=2))
    else:
        print('{} blocks -> {} retained (including virtual exit); {} summaries'.format(result['original_blocks'], len(result['anchors']), len(result['summaries'])))
        print('entry={} virtualExit={} limits={} complete={} truncation={}'.format(result['entry'], result['virtualExit'], result['limits'], result['complete'], result['truncation']))
        for a in result['anchors']:
            events = a['events']
            if 'eventBci' in a:
                events = ['{} [bci={}]'.format(event, a['eventBci'][event.split(':', 1)[0]])
                          for event in events]
            print('  {}: {}'.format(a['id'], ' | '.join(events) or '(entry/virtual exit)'))
        for s in result['summaries']:
            path = str(s['from']) + ''.join(' -{}-> {}'.format(e['kind'], e['to']) for e in s['witness'])
            print('  {} -> {} [{}]{}: {}'.format(s['from'], s['to'], ','.join(s['kinds']), ' SELF' if s['from'] == s['to'] else '', path))
        print('collapsed cyclic components (including unreachable): {}'.format(result['collapsed_cycles']))
    return 0 if result['complete'] else 1


if __name__ == '__main__':
    sys.exit(main())
