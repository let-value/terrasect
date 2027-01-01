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
    def test_scc_local_suggestions_preserve_bridge_and_layer_dag(self):
        nodes = {"a", "b", "c", "d"}
        adj = {"a": {"b", "c"}, "b": {"a"}, "c": {"d"}, "d": {"c"}}
        components = shape.sccs(nodes, adj)
        self.assertEqual(components, [["a", "b"], ["c", "d"]])
        cuts = shape.intra_scc_suggestions(components, adj)
        self.assertTrue(cuts)
        self.assertTrue(all(any(a in component and b in component for component in components)
                            for a, b in cuts))
        self.assertNotIn(("a", "c"), cuts)
        residual = {v: set(adj.get(v, ())) - {b for a, b in cuts if a == v} for v in nodes}
        self.assertEqual(shape.sccs(nodes, residual), [])
        layers = shape.layering(nodes, adj, components)
        self.assertLess(layers["c"], layers["a"])
        self.assertEqual(layers["a"], layers["b"])
        self.assertEqual(layers["c"], layers["d"])

    def test_dag_and_isolated_node_layering(self):
        nodes = {"base", "top", "alone"}
        adj = {"top": {"base"}}
        components = shape.sccs(nodes, adj)
        self.assertEqual(components, [])
        layers = shape.layering(nodes, adj, [["alone"], ["base"], ["top"]])
        self.assertEqual(layers, {"alone": 0, "base": 0, "top": 1})
        self.assertEqual(shape.intra_scc_suggestions(components, adj), [])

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
        nodes, deps, _ = shape.build_graph(fanout, fanin)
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
        for script, modes in (("insights.py", ("all", "hubs", "seams", "cycles", "dead")),
                              ("shape.py", ("all", "hubs", "cycles", "layers", "clusters"))):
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
