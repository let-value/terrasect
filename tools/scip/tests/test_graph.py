import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

SCRIPTS = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(SCRIPTS))
import insights
import shape

P = insights.PREFIX + "terrasect/"
MAIN = "common/src/main/kotlin/terrasect/"
TEST = "common/src/test/kotlin/terrasect/"


def document(path, definitions=(), mentions=()):
    return {"relative_path": path, "symbols": [{"symbol": s} for s in definitions],
            "occurrences": [{"symbol": s} for s in mentions]}


class GraphTest(unittest.TestCase):
    def test_sccs_exclude_bridge_and_preserve_members(self):
        nodes = {"a", "b", "c", "d"}
        adj = {"a": {"b", "c"}, "b": {"a"}, "c": {"d"}, "d": {"c"}}
        self.assertEqual(shape.sccs(nodes, adj), [["a", "b"], ["c", "d"]])

    def test_dag_and_isolated_nodes_have_no_cycles(self):
        self.assertEqual(shape.sccs({"base", "top", "alone"}, {"top": {"base"}}), [])

    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.path = Path(self.temp.name) / "fixture.json"
        self.a, self.b, self.c = P + "One#", P + "One#Nested#", P + "Other/One#"
        self.amb, self.missing = P + "Amb#", P + "Missing#"
        self.fixture = {"metadata": {"project_root": "file:///sources"}, "documents": [
            document(MAIN + "Definitions.kt", [self.a, self.b, self.c, self.amb],
                     [self.a, self.b, self.c]),
            document(MAIN + "Use.kt", [], [self.b, self.c, self.amb, self.missing,
                     "scip-java maven external 1 external/Type#"]),
            document(MAIN + "Duplicate.kt", [self.amb]),
            document(TEST + "UseTest.kt", [], [self.a]),
            document("fabric/src/main/kotlin/Outside.kt", [self.missing], [self.a]),
        ]}
        self.path.write_text(json.dumps(self.fixture))

    def test_ownership_and_scope(self):
        docs, owners, occurrences = insights.load(self.path)
        types, fanin, fanout, dead = insights.analyze(docs, owners, occurrences)
        target = MAIN + "Definitions.kt"
        self.assertEqual(len(types), 5)
        self.assertEqual(owners[self.b], {target})
        self.assertEqual(len(owners[self.amb]), 2)
        self.assertNotIn(self.missing, owners)
        self.assertEqual(dict(fanout), {MAIN + "Use.kt": {target}, TEST + "UseTest.kt": {target}})
        self.assertEqual(fanin[target], {MAIN + "Use.kt", TEST + "UseTest.kt"})
        nodes, deps = shape.build_graph(fanout)
        self.assertEqual(nodes, {MAIN + "Use.kt", target})
        self.assertEqual(deps[MAIN + "Use.kt"], {target})
        self.assertEqual(dead, [])

    def test_exact_symbol_ids(self):
        self.fixture["documents"][1]["occurrences"] = [{"symbol": self.c}]
        self.path.write_text(json.dumps(self.fixture))
        docs, owners, occurrences = insights.load(self.path)
        _, _, _, dead = insights.analyze(docs, owners, occurrences)
        self.assertIn(("terrasect/One#Nested#", [MAIN + "Definitions.kt"]), dead)
        self.assertNotIn(("terrasect/Other/One#", [MAIN + "Definitions.kt"]), dead)

    def test_cli_rejects_invalid_or_empty_index(self):
        cases = (
            ([], "root must be an object"),
            ({}, "documents array"),
            ({"documents": {}}, "documents array"),
            ({"documents": [None]}, "relative_path"),
            ({"documents": [{"relative_path": MAIN + "Bad.kt", "symbols": {}}]}, "symbols"),
            ({"documents": [{"relative_path": MAIN + "Bad.kt", "occurrences": [None]}]}, "occurrences"),
            ({"documents": []}, "no in-scope"),
            ({"documents": [document("fabric/src/main/java/Outside.java", [self.a])]}, "no in-scope"),
            ({"documents": [document(MAIN + "Empty.kt")]}, "no first-party type symbols"),
        )
        for index, message in cases:
            self.path.write_text(json.dumps(index))
            for script in ("insights.py", "shape.py"):
                with self.subTest(index=index, script=script):
                    result = subprocess.run(
                        [sys.executable, str(SCRIPTS / script), "--index", str(self.path)],
                        text=True, capture_output=True)
                    self.assertNotEqual(result.returncode, 0)
                    self.assertIn(message, result.stderr)
                    self.assertNotIn("Traceback", result.stderr)
                    self.assertNotIn("ownership:", result.stdout)

    def test_cli_reports_partial_source_coverage(self):
        for script in ("insights.py", "shape.py"):
            result = subprocess.check_output(
                [sys.executable, str(SCRIPTS / script), "--index", str(self.path)], text=True)
            self.assertIn("3 indexed main", result)
            self.assertIn("1 indexed test", result)
            self.assertIn("partial coverage", result)
            self.assertIn("does not verify source contents or index freshness", result)
            self.assertIn("other loaders, generated sources outside this scope, and unindexed code are excluded", result)

    def test_cli_modes_deterministic(self):
        for script, modes in (("insights.py", ("all", "hubs", "seams", "dead")),
                              ("shape.py", ("cycles",))):
            for mode in modes:
                outputs = []
                for seed in ("1", "2"):
                    env = dict(os.environ, PYTHONHASHSEED=seed)
                    outputs.append(subprocess.check_output(
                        [sys.executable, str(SCRIPTS / script), mode, "--index", str(self.path)],
                        text=True, env=env))
                self.assertEqual(outputs[0], outputs[1], (script, mode))
                self.assertIn("3 uniquely owned, 1 ambiguous, 1 missing", outputs[0])
                self.assertIn("2 directed cross-file edges", outputs[0])


if __name__ == "__main__":
    unittest.main()
