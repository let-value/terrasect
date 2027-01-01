import json
import os
import pathlib
import runpy
import shutil
import subprocess
import sys
import tempfile
import unittest


ASK = pathlib.Path(__file__).resolve().parents[1] / "ask.py"


class CruxAskTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.runner = pathlib.Path(self.temp.name) / "fake-crux"
        self.runner.write_text('''#!/usr/bin/env python3
import json, os, sys
for line in sys.stdin:
    request = json.loads(line)
    if request.get("method") == "tools/call":
        params = request["params"]
        open(os.environ["CAPTURE"], "w").write(json.dumps(params))
        mode = os.environ.get("MODE", "success")
        if mode == "missing": continue
        elif mode == "malformed": print(json.dumps({"jsonrpc":"2.0", "id":2, "result":{"content":[None]}})); continue
        elif mode == "empty": print(json.dumps({"jsonrpc":"2.0", "id":2, "result":{"content":[]}})); continue
        elif mode == "exit": sys.exit(7)
        elif mode == "rpc": print(json.dumps({"jsonrpc":"2.0", "id":2, "error":{"code":-32602,"message":"bad args"}}))
        elif params["name"] not in ("scip_map", "scip_find", "scip_callers", "scip_refs"):
            print(json.dumps({"jsonrpc":"2.0", "id":2, "result":{"isError":True,"content":[{"type":"text","text":"unknown tool"}]}}))
        elif (params["name"] == "scip_map" and "names" not in params["arguments"]) or (params["name"] in ("scip_find", "scip_callers", "scip_refs") and "name" not in params["arguments"]):
            print(json.dumps({"jsonrpc":"2.0", "id":2, "result":{"isError":True,"content":[{"type":"text","text":"missing required argument"}]}}))
        else: print(json.dumps({"jsonrpc":"2.0", "id":2, "result":{"content":[{"type":"text","text":"ok"}]}}))
    elif request.get("method") == "tools/list":
        print(json.dumps({"jsonrpc":"2.0", "id":2, "result":{"tools":[
          {"name":"scip_find", "inputSchema":{"type":"object", "properties":{"name":{"type":"string"},"limit":{"type":"integer","default":20}},"required":["name"]}},
          {"name":"scip_map", "inputSchema":{"type":"object", "properties":{"names":{"type":"array"},"ref_limit":{"type":"integer","default":20}},"required":["names"]}},
          {"name":"scip_callers", "inputSchema":{"type":"object", "properties":{"name":{"type":"string"},"limit":{"type":"integer","default":40}},"required":["name"]}},
          {"name":"scip_refs", "inputSchema":{"type":"object", "properties":{"name":{"type":"string"},"limit":{"type":"integer","default":40}},"required":["name"]}}
        ]}}))
''')
        self.runner.chmod(0o755)
        self.project = pathlib.Path(self.temp.name) / "project"
        self.project.mkdir()
        self.ask = self.project / "tools/crux/ask.py"
        self.ask.parent.mkdir(parents=True)
        shutil.copyfile(ASK, self.ask)
        self.index = self.project / "index.scip"
        self.index.write_bytes(b"synthetic index contents")
        self.capture = pathlib.Path(self.temp.name) / "request.json"

    def tearDown(self):
        self.temp.cleanup()

    def run_ask(self, *args, mode="success"):
        env = dict(os.environ, CAPTURE=str(self.capture), MODE=mode, CRUX=str(self.runner))
        return subprocess.run([sys.executable, str(self.ask), *args],
                              text=True, capture_output=True, env=env, cwd=self.ask.parent)

    def test_success_and_bounded_defaults_with_override(self):
        result = self.run_ask("scip_map", '{"names":["Thing"]}')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stdout.strip(), "ok")
        arguments = json.loads(self.capture.read_text())["arguments"]
        self.assertEqual(arguments["ref_limit"], 5)
        self.assertEqual(pathlib.Path(arguments["project_root"]), self.project.resolve())
        result = self.run_ask("scip_map", '{"names":["Thing"],"ref_limit":80}')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(json.loads(self.capture.read_text())["arguments"]["ref_limit"], 80)
        result = self.run_ask("scip_find", '{"name":"Thing"}')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(json.loads(self.capture.read_text())["arguments"]["limit"], 10)
        result = self.run_ask("scip_callers", '{"name":"Thing"}')
        self.assertEqual(result.returncode, 0, result.stderr)
        arguments = json.loads(self.capture.read_text())["arguments"]
        self.assertEqual((arguments["depth"], arguments["limit"]), (1, 10))
        result = self.run_ask("scip_refs", '{"name":"Thing"}')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(json.loads(self.capture.read_text())["arguments"]["limit"], 10)
        result = self.run_ask("scip_refs", '{"name":"Thing","limit":25}')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(json.loads(self.capture.read_text())["arguments"]["limit"], 25)

    def test_unknown_tool_or_invalid_argument_is_reported(self):
        result = self.run_ask("scip_whatever")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("unknown tool", result.stderr)
        result = self.run_ask("scip_map", '{"name":"Thing"}')
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("missing required argument", result.stderr)
        result = self.run_ask("scip_map", "not-json")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("invalid JSON", result.stderr)

    def test_rpc_error_and_missing_reply_are_nonzero(self):
        result = self.run_ask("scip_map", '{"names":["Thing"]}', mode="rpc")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("JSON-RPC error", result.stderr)
        result = self.run_ask("scip_map", '{"names":["Thing"]}', mode="missing")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("no reply", result.stderr)

    def test_help_and_list_need_no_index_and_show_schema(self):
        self.index.unlink()
        for option in ("--help", "--list"):
            result = self.run_ask(option)
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertIn("scip_find  name*, limit=10", result.stdout)
            self.assertIn("scip_map  names*, ref_limit=5", result.stdout)
            self.assertIn("scip_callers  name*, limit=10", result.stdout)
            self.assertIn("scip_refs  name*, limit=10", result.stdout)

    def test_query_requires_index(self):
        self.index.unlink()
        result = self.run_ask("scip_find", '{"name":"Thing"}')
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("index.scip missing", result.stderr)

    def test_changed_index_is_copied(self):
        self.index.write_bytes(b"new index contents")
        nav = self.project / ".scip-nav"
        nav.mkdir()
        cached_index = nav / "index.scip"
        cached_index.write_bytes(b"old index contents")
        result = self.run_ask("scip_find", '{"name":"Thing"}')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(cached_index.read_bytes(), b"new index contents")
        self.assertEqual(list(nav.iterdir()), [cached_index])

    def test_malformed_empty_and_process_failure_are_nonzero(self):
        for mode, expected in (("malformed", "invalid content"), ("empty", "no text"), ("exit", "status 7")):
            result = self.run_ask("scip_map", '{"names":["Thing"]}', mode=mode)
            self.assertNotEqual(result.returncode, 0)
            self.assertIn(expected, result.stderr)

    def test_timeout_uses_subprocess_builtin(self):
        namespace = runpy.run_path(str(ASK), run_name="ask_test")
        original = subprocess.run
        def timeout(*args, **kwargs):
            self.assertEqual(kwargs.get("timeout"), namespace["TIMEOUT_SECONDS"])
            raise subprocess.TimeoutExpired(args[0], kwargs["timeout"])
        subprocess.run = timeout
        try:
            with self.assertRaisesRegex(RuntimeError, "timed out"):
                namespace["exchange"]("crux", [])
        finally:
            subprocess.run = original


if __name__ == "__main__":
    unittest.main()
