import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest


SCRIPT = Path(__file__).resolve().parents[1] / "index.sh"
FAKE = """#!/usr/bin/env python3
import json, os, pathlib, sys
args = sys.argv[1:]
with open(os.environ['LOG'], 'a') as log:
    log.write(json.dumps([pathlib.Path(sys.argv[0]).name, args]) + '\\n')
if pathlib.Path(sys.argv[0]).name == 'gradlew':
    sys.exit(int(os.environ.get('CLEAN_STATUS', '0')))
output = pathlib.Path(args[args.index('--output') + 1])
target = pathlib.Path(args[args.index('--targetroot') + 1])
assert target.is_dir() and not list(target.iterdir()) and not output.exists()
if os.environ.get('MODE') == 'zero':
    output.touch()
elif os.environ.get('MODE') != 'empty':
    output.write_text('new index')
sys.exit(int(os.environ.get('INDEX_STATUS', '0')))
"""


class IndexTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        (self.root / "tools/scip").mkdir(parents=True)
        shutil.copy(SCRIPT, self.root / "tools/scip/index.sh")
        (self.root / "stonecutter.gradle.kts").write_text('stonecutter active "26.2.x"\n')
        for name in ("gradlew", "scip-java"):
            path = self.root / name
            path.write_text(FAKE)
            path.chmod(0o755)
        (self.root / "index.scip").write_text("old index")
        self.env = dict(os.environ, SCIP_JAVA=str(self.root / "scip-java"), LOG=str(self.root / "log"))

    def run_index(self, *args, **env):
        return subprocess.run(["bash", str(self.root / "tools/scip/index.sh"), *args],
                              env=dict(self.env, **env), capture_output=True, text=True)

    def events(self):
        path = self.root / "log"
        return [json.loads(line) for line in path.read_text().splitlines()] if path.exists() else []

    def test_default_and_fresh_runs(self):
        for _ in range(2):
            result = self.run_index()
            self.assertEqual(result.returncode, 0, result.stderr)
        events = self.events()
        self.assertEqual([e[0] for e in events], ["gradlew", "scip-java"] * 2)
        roots = []
        outputs = []
        for clean, index in (events[:2], events[2:]):
            self.assertIn(":common:26.2.x:clean", clean[1])
            args = index[1]
            self.assertEqual(args[0], "index")
            self.assertIn(":common:26.2.x:testClasses", args)
            self.assertNotIn(":common:26.2.x:clean", args)
            self.assertIn("--no-build-cache", args)
            self.assertIn("--no-configuration-cache", args)
            self.assertIn("--no-parallel", args)
            self.assertIn("--max-workers=2", args)
            roots.append(args[args.index("--targetroot") + 1])
            outputs.append(args[args.index("--output") + 1])
        self.assertNotEqual(*roots)
        self.assertNotEqual(*outputs)
        self.assertEqual((self.root / "index.scip").read_text(), "new index")
        self.assertFalse(list(self.root.glob(".scip-index.*")))

    def test_e2e_scope_and_version(self):
        result = self.run_index("--e2e", SCIP_MAX_WORKERS="3")
        self.assertEqual(result.returncode, 0, result.stderr)
        clean, index = self.events()
        self.assertIn(":e2e:26.2.x:clean", clean[1])
        self.assertIn(":e2e:26.2.x:compileGametestKotlin", index[1])
        self.assertIn(":e2e:26.2.x:compileGametestJava", index[1])
        self.assertIn("--max-workers=3", index[1])
        (self.root / "stonecutter.gradle.kts").write_text('stonecutter active "1.21.1"\n')
        self.assertNotEqual(self.run_index("--e2e").returncode, 0)
        self.assertEqual(len(self.events()), 2)

    def test_failures_preserve_previous_index(self):
        for env in ({"CLEAN_STATUS": "1"}, {"INDEX_STATUS": "1"}, {"MODE": "empty"}, {"MODE": "zero"}):
            with self.subTest(env=env):
                self.assertNotEqual(self.run_index(**env).returncode, 0)
                self.assertEqual((self.root / "index.scip").read_text(), "old index")
                self.assertFalse(list(self.root.glob(".scip-index.*")))

    def test_custom_tasks_and_clean_guard(self):
        result = self.run_index(":fabric:26.2.x:classes", "--stacktrace")
        self.assertEqual(result.returncode, 0, result.stderr)
        events = self.events()
        self.assertEqual(len(events), 1)
        self.assertIn(":fabric:26.2.x:classes", events[0][1])
        self.assertIn("--stacktrace", events[0][1])
        self.assertIn("--rerun-tasks", events[0][1])
        for arg in ("clean", ":e2e:26.2.x:clean", "cle", "cleanTest", "--build-cache"):
            result = self.run_index(arg)
            self.assertNotEqual(result.returncode, 0, arg)
            self.assertIn("Unsupported custom argument", result.stderr)
        self.assertEqual(len(self.events()), 1)


if __name__ == "__main__":
    unittest.main()
