import copy
import importlib.util
import json
from pathlib import Path
import re
import random
import subprocess
import sys
import unittest

HERE = Path(__file__).parent
spec = importlib.util.spec_from_file_location('event_slice', HERE.parent / 'event-slice' / 'slice.py')
slicer = importlib.util.module_from_spec(spec)
spec.loader.exec_module(slicer)


class SliceTest(unittest.TestCase):
    def setUp(self):
        self.data = json.loads((HERE / 'fixtures' / 'event-slice.json').read_text())
        self.patterns = [re.compile(x) for x in ('setup', 'consume', 'cleanup')]

    def test_reduction_and_witnesses(self):
        result = slicer.slice_graph(self.data, self.patterns)
        summaries = {(s['from'], s['to'], tuple(s['kinds'])): s for s in result['summaries']}
        self.assertEqual(len(result['anchors']), 5)
        self.assertIn((1, 9, ('normal', 'exceptional-exit')), summaries)
        self.assertIn((4, 6, ('normal',)), summaries)
        self.assertIn((4, 6, ('normal', 'exception')), summaries)
        self.assertIn((6, 9, ('normal', 'normal-exit')), summaries)
        self.assertIn([3], result['collapsed_cycles'])
        self.assertEqual(len(summaries[(1, 4, ('normal',))]['witness']), 2)
        edges = {(e['from'], e['kind'], e['to']) for e in self.data['edges']}
        for summary in result['summaries']:
            witness = summary['witness']
            self.assertEqual(witness[0]['from'], summary['from'])
            self.assertEqual(witness[-1]['to'], summary['to'])
            for i, edge in enumerate(witness):
                self.assertIn((edge['from'], edge['kind'], edge['to']), edges)
                if i:
                    self.assertEqual(witness[i-1]['to'], edge['from'])
        self.assertTrue(result['complete'])

    def test_self_path_and_global_limits(self):
        data = copy.deepcopy(self.data)
        data['edges'].append({'from': 6, 'to': 6, 'kind': 'normal'})
        complete = slicer.slice_graph(data, self.patterns)
        self.assertTrue(any(s['from'] == s['to'] == 6 for s in complete['summaries']))
        for option, value, field in (('max_states', 2, 'explored_states'),
                                     ('max_summaries', 1, None),
                                     ('max_witness_edges', 1, 'witness_edges')):
            with self.subTest(option=option):
                result = slicer.slice_graph(data, self.patterns, **{option: value})
                self.assertFalse(result['complete'])
                self.assertEqual(result['truncation']['limit'], option)
                if field:
                    self.assertLessEqual(result[field], value)
                self.assertLessEqual(len(result['summaries']), 1 if option == 'max_summaries' else 100)
                self.assertEqual(result['witness_edges'], sum(len(s['witness']) for s in result['summaries']))

    def test_global_budget_across_sources(self):
        data = {'blocks': [{'id': i, 'events': ['anchor']} for i in range(4)],
                'entry': 0, 'virtualExit': 4,
                'edges': [{'from': i, 'to': i + 1, 'kind': 'normal'} for i in range(3)]}
        result = slicer.slice_graph(data, [re.compile('anchor')], max_states=2)
        self.assertEqual(result['explored_states'], 2)
        self.assertEqual(result['truncation'], {'limit': 'max_states', 'source': 2})
        self.assertEqual(len(result['summaries']), 2)

    def test_deterministic_tie_and_cli_status(self):
        data = copy.deepcopy(self.data)
        expected = slicer.slice_graph(data, self.patterns)
        data['edges'].reverse()
        self.assertEqual(expected, slicer.slice_graph(data, self.patterns))
        cmd = [sys.executable, str(HERE.parent / 'event-slice' / 'slice.py'), str(HERE / 'fixtures' / 'event-slice.json'),
               '--anchor', 'setup', '--anchor', 'consume', '--anchor', 'cleanup', '--json']
        partial = subprocess.run(cmd + ['--max-summaries', '1'], capture_output=True, text=True)
        self.assertEqual(partial.returncode, 1)
        self.assertFalse(json.loads(partial.stdout)['complete'])
        invalid = subprocess.run(cmd + ['--max-states', '500001'], capture_output=True, text=True)
        self.assertEqual(invalid.returncode, 2)

    def test_seeded_graphs_match_independent_fixed_point(self):
        # Independent set-based oracle, not the implementation's BFS.
        rng = random.Random(1729)
        for case in range(300):
            n = rng.randrange(2, 9)
            anchors = {0, n, rng.randrange(n)}
            edges = [
                {'from': x, 'to': y, 'kind': kind}
                for x in range(n)
                for y in range(n + 1)
                for kind in (('normal', 'exception') if y < n else
                             ('normal-exit', 'exceptional-exit'))
                if rng.random() < 0.13
            ]
            data = {'blocks': [{'id': x, 'events': ['anchor'] if x in anchors else []}
                               for x in range(n)],
                    'edges': edges, 'entry': 0, 'virtualExit': n}
            actual = slicer.slice_graph(data, [re.compile('anchor')],
                                        max_summaries=1000, max_witness_edges=20000)
            self.assertTrue(actual['complete'], case)
            expected = set()
            for source in anchors:
                reachable = {(source, frozenset())}
                while True:
                    additions = set()
                    for node, kinds in reachable:
                        for edge in edges:
                            if edge['from'] != node:
                                continue
                            target = edge['to']
                            new_kinds = kinds | {edge['kind']}
                            if target in anchors:
                                expected.add((source, target, new_kinds))
                            else:
                                additions.add((target, new_kinds))
                    if additions <= reachable:
                        break
                    reachable |= additions
            found = {(s['from'], s['to'], frozenset(s['kinds']))
                     for s in actual['summaries']}
            self.assertEqual(found, expected, case)
            for summary in actual['summaries']:
                witness = summary['witness']
                self.assertTrue(all(e in edges for e in witness), case)
                self.assertEqual(witness[0]['from'], summary['from'], case)
                self.assertEqual(witness[-1]['to'], summary['to'], case)
                self.assertTrue(all(a['to'] == b['from']
                                    for a, b in zip(witness, witness[1:])), case)
                self.assertEqual(frozenset(e['kind'] for e in witness),
                                 frozenset(summary['kinds']), case)

    def test_bytecode_provenance_preserves_anchored_patterns_and_witnesses(self):
        data = {'entry': 0, 'virtualExit': 3,
                'blocks': [{'id': 0, 'events': []},
                           {'id': 1, 'events': ['1: call setup() (opcode 184)', '2: RETURN']},
                           {'id': 2, 'events': ['4: ATHROW']}],
                'edges': [{'from': 0, 'to': 1, 'kind': 'normal'},
                          {'from': 1, 'to': 3, 'kind': 'normal-exit'},
                          {'from': 0, 'to': 2, 'kind': 'normal'},
                          {'from': 2, 'to': 3, 'kind': 'exceptional-exit'}]}
        patterns = [re.compile(r'\)$'), re.compile('RETURN$'), re.compile('ATHROW$')]
        expected = slicer.slice_graph(data, patterns)
        self.assertFalse(any('eventBci' in a for a in expected['anchors']))
        data['instructionBci'] = [None, 0, 3, None, 4]
        actual = slicer.slice_graph(data, patterns)
        self.assertEqual(actual['anchors'][1]['eventBci'], {'1': 0, '2': 3})
        self.assertEqual(actual['anchors'][2]['eventBci'], {'4': 4})
        self.assertEqual(actual['anchors'][-1]['eventBci'], {})
        self.assertEqual(actual['summaries'], expected['summaries'])
        for anchor in actual['anchors']:
            anchor.pop('eventBci')
        self.assertEqual(actual, expected)
        for malformed in ([None, 0, 0, None, 4], [None, 0, None, None, 4],
                          [None, 0, 3], [False, 0, 3, None, 4],
                          [None, 0, 3, None, 65535], {}):
            data['instructionBci'] = malformed
            with self.subTest(malformed=malformed), self.assertRaises(ValueError):
                slicer.slice_graph(data, patterns)
        data['instructionBci'] = [None, 0, 3, None, 4]
        data['blocks'][2]['events'].append('1: call setup() (opcode 184)')
        with self.assertRaises(ValueError):
            slicer.slice_graph(data, patterns)

    def test_rejects_bad_graphs_and_anchors(self):
        for change in ('duplicate', 'endpoint', 'kind', 'exit'):
            data = copy.deepcopy(self.data)
            if change == 'duplicate':
                data['blocks'].append(copy.deepcopy(data['blocks'][0]))
            elif change == 'endpoint':
                data['edges'][0]['to'] = 999
            elif change == 'kind':
                data['edges'][0]['kind'] = 'mystery'
            else:
                data['edges'][0]['kind'] = 'normal-exit'
            with self.subTest(change=change), self.assertRaises(ValueError):
                slicer.slice_graph(data, self.patterns)
        with self.assertRaises(ValueError):
            slicer.slice_graph(self.data, [re.compile('missing')])
        with self.assertRaises(ValueError):
            slicer.slice_graph(self.data, self.patterns, max_anchors=4)


if __name__ == '__main__':
    unittest.main()
