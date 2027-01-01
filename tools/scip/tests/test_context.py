import contextlib
import importlib.util
import io
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

SCRIPT = Path(__file__).resolve().parents[1] / 'context.py'
sys.path.insert(0, str(SCRIPT.parent))
spec = importlib.util.spec_from_file_location('context', SCRIPT)
context = importlib.util.module_from_spec(spec)
spec.loader.exec_module(context)
P = 'scip-java maven . . terrasect/'
BASE = 'common/src/main/kotlin/terrasect/'


def occurrence(symbol, line, definition=False, end=None):
    item = {'symbol': symbol, 'TypedRange': {'SingleLineRange': {'line': line, 'end_character': 3}}}
    if definition:
        item['symbol_roles'] = 1
        item['TypedEnclosingRange'] = {'MultiLineEnclosingRange': {'start_line': line, 'end_line': end, 'end_character': 1}}
    return item


def doc(path, symbols, occurrences, text=None):
    result = {'relative_path': path, 'symbols': [{'symbol': s, 'kind': 7} for s in symbols], 'occurrences': occurrences}
    if text is not None:
        result['text'] = text
    return result


class ContextTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.index = Path(self.tmp.name) / 'fixture.json'
        self.a, self.b, self.c = P + 'a/Seed#', P + 'b/Use#', P + 'c/Other#'
        self.data = {'documents': [
            doc(BASE + 'Seed.kt', [self.a], [occurrence(self.a, 1, True, 9), occurrence(self.c, 3)]),
            doc(BASE + 'Use.kt', [self.b], [occurrence(self.b, 0, True, 9), occurrence(self.a, 4)]),
            doc(BASE + 'Other.kt', [self.c], [occurrence(self.c, 0, True, 8)]),
        ]}

    def run_cli(self, *args, hashseed='1'):
        self.index.write_text(json.dumps(self.data))
        return subprocess.run([sys.executable, str(SCRIPT), '--index', str(self.index), *args],
                              text=True, capture_output=True, env={**os.environ, 'PYTHONHASHSEED': hashseed})

    def test_directions_determinism_and_partial(self):
        a = self.run_cli('Seed', 'unknown')
        self.assertEqual(a.returncode, 0, a.stderr)
        self.assertEqual(a.stdout, self.run_cli('Seed', 'unknown', hashseed='2').stdout)
        self.assertIn('1-hop incoming :5 terrasect.a.Seed', a.stdout)
        self.assertIn('1-hop outgoing M/Seed.kt:4', a.stdout)
        self.assertIn('seed: terrasect.a.Seed M/Seed.kt:2', a.stdout)
        self.assertIn('resolved 1/2 seeds', a.stdout)
        self.assertIn('no E2E index coverage', a.stdout)

    def test_qualified_overloads_and_exact_id(self):
        first, second = P + 'a/Seed#run().', P + 'a/Seed#run(+1).'
        self.data['documents'][0]['symbols'].extend([{'symbol': first, 'kind': 7}, {'symbol': second, 'kind': 7}])
        ambiguous = self.run_cli('Seed.run')
        self.assertNotEqual(ambiguous.returncode, 0)
        self.assertIn(first, ambiguous.stdout)
        self.assertIn(second, ambiguous.stdout)
        self.assertIn('resolved 0/1', ambiguous.stdout)
        exact = self.run_cli(first)
        self.assertEqual(exact.returncode, 0)
        self.assertIn(first, exact.stdout)
        self.assertIn('M/Seed.kt', exact.stdout)
        self.assertIn('resolved 1/1 seeds', exact.stdout)
        self.assertNotEqual(self.run_cli('unknown').returncode, 0)
        self.data['documents'][0]['symbols'].pop()
        self.assertEqual(self.run_cli('Seed.run').returncode, 0)

    def test_malformed_ranges_and_duplicate_ownership(self):
        self.data['documents'][1]['occurrences'][1]['TypedRange']['SingleLineRange']['line'] = -1
        self.data['documents'][0]['occurrences'][0]['TypedRange']['SingleLineRange']['end_character'] = -2
        out = self.run_cli('Seed').stdout
        self.assertNotIn('M/Use.kt', out)
        self.assertIn('M/Seed.kt [', out)
        self.data['documents'].append(doc(BASE + 'Duplicate.kt', [self.a], []))
        self.assertNotEqual(self.run_cli(self.a).returncode, 0)

    def test_freshness_and_indexed_import_filter(self):
        original = context.ROOT
        context.ROOT = Path(self.tmp.name)
        self.addCleanup(setattr, context, 'ROOT', original)
        path = BASE + 'Seed.kt'
        file = context.ROOT / path
        file.parent.mkdir(parents=True)
        file.write_text('old\n')
        d = doc(path, [], [], 'old\n')
        self.assertEqual(context.freshness(d), 'current')
        file.write_text('new\n')
        self.assertEqual(context.freshness(d), 'changed')
        d.pop('text')
        self.assertEqual(context.freshness(d), 'unknown')
        file.unlink()
        self.assertEqual(context.freshness(d), 'missing')
        self.data['documents'][1]['text'] = '\n'.join(['abc'] * 4 + ['import Seed'] + ['abc'] * 6)
        output = io.StringIO()
        with contextlib.redirect_stdout(output):
            context.query(self.data, {d['relative_path'] for d in self.data['documents']}, ['Seed'], 8, 1)
        self.assertNotIn('M/Use.kt', output.getvalue())

    def test_ranked_evidence_and_bounds(self):
        rare = P + 'a/Seed#rare().'
        self.data['documents'][0]['symbols'].append({'symbol': rare, 'kind': 7})
        self.data['documents'][1]['occurrences'].append(occurrence(rare, 7))
        for i in range(4):
            self.data['documents'].append(doc(BASE + f'Extra{i}.kt', [], [occurrence(self.a, 2)]))
        out = self.run_cli('Seed', '--top', '1').stdout
        rows = out.split('files (', 1)[1].splitlines()[1:]
        self.assertEqual(len(rows), 1)
        self.assertIn('M/Use.kt', rows[0])
        self.assertIn(':8 terrasect.a.Seed.rare', rows[0])
        self.assertNotIn('2-hop', out)
        self.assertIn('files: showing 1/6 candidates', out)
        self.assertIn('file list truncated', out)
        self.assertNotEqual(self.run_cli('Seed', '--top', '13').returncode, 0)

    def test_invalid_index_fields_and_paths(self):
        for path in (BASE + '../escape.kt', '/tmp/escape.kt', BASE + 'x\\y.kt', BASE + './x.kt'):
            with self.subTest(path=path):
                self.data['documents'][0]['relative_path'] = path
                result = self.run_cli('Seed')
                self.assertNotEqual(result.returncode, 0)
                self.assertIn('unsafe document path', result.stderr)
                self.assertNotIn('Traceback', result.stderr)
        self.data['documents'][0]['relative_path'] = BASE + 'Seed.kt'
        self.data['documents'].append(self.data['documents'][0])
        self.assertIn('duplicate document path', self.run_cli('Seed').stderr)
        self.data['documents'].pop()
        for role in ('1', None, True, -1):
            self.data['documents'][0]['occurrences'][0]['symbol_roles'] = role
            result = self.run_cli('Seed')
            self.assertIn('invalid symbol_roles', result.stderr)
            self.assertNotIn('Traceback', result.stderr)
        self.data['documents'][0]['occurrences'][0]['symbol_roles'] = 1
        self.data['documents'][0]['text'] = []
        self.assertIn('invalid text', self.run_cli('Seed').stderr)

    def test_duplicate_symbol_record_and_line_only_validation(self):
        self.data['documents'][0]['symbols'].append({'symbol': self.a, 'kind': 7})
        result = self.run_cli(self.a)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('ambiguous seed', result.stdout)
        self.assertIn('resolved 0/1 seeds', result.stdout)
        extent = ((0, 100), (0, 101))
        self.assertTrue(context.valid_in_text(extent, {'text': 'a'}))
        self.assertFalse(context.valid_in_text(((1, 0), (1, 1)), {'text': 'a'}))

    def test_second_hop_limits_are_reported(self):
        for i in range(41):
            symbol = P + f'extra/Thing{i}#'
            self.data['documents'][0]['occurrences'].append(occurrence(symbol, 3))
            self.data['documents'].append(doc(BASE + f'Thing{i}.kt', [symbol], []))
        for i in range(31):
            self.data['documents'].append(doc(BASE + f'Ref{i}.kt', [], [occurrence(P + 'extra/Thing0#', 1)]))
        result = self.run_cli('Seed', '--depth', '2')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn('frontier symbols explored', result.stdout)
        self.assertIn('second hop truncated', result.stdout)
        self.assertRegex(result.stdout, r'40/\d+ frontier symbols explored')
        self.data = {'documents': [
            doc(BASE + 'Seed.kt', [self.a], [occurrence(self.a, 0, True, 9), occurrence(self.b, 2)]),
            doc(BASE + 'Use.kt', [self.b], []),
        ]}
        for i in range(35):
            self.data['documents'].append(doc(BASE + f'Ref{i}.kt', [], [occurrence(self.b, 1)]))
        result = self.run_cli('Seed', '--depth', '2')
        self.assertIn('6 references omitted by per-direction limit', result.stdout)

    def test_two_hops_are_optional_and_bounded(self):
        extra = P + 'd/Extra#'
        self.data['documents'][1]['occurrences'].append(occurrence(extra, 5))
        self.data['documents'].append(doc(BASE + 'Extra.kt', [extra], [occurrence(extra, 0, True, 2)]))
        self.assertNotIn('M/Extra.kt', self.run_cli('Seed').stdout)
        self.assertIn('2-hop outgoing', self.run_cli('Seed', '--depth', '2').stdout)
        self.data = {'documents': []}
        self.assertNotEqual(self.run_cli('Seed').returncode, 0)


if __name__ == '__main__':
    unittest.main()
