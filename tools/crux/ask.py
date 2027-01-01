#!/usr/bin/env python3
"""Small, checked MCP-over-stdio client for the Crux CLI."""
import json
import os
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

TIMEOUT_SECONDS = 120


def exchange(runner, messages):
    payload = "\n".join(json.dumps(m) for m in messages) + "\n"
    command = [runner, "--profile", "full"]
    try:
        proc = subprocess.run(command, input=payload, text=True, capture_output=True,
                             timeout=TIMEOUT_SECONDS)
    except subprocess.TimeoutExpired as exc:
        raise RuntimeError(f"Crux timed out after {TIMEOUT_SECONDS} seconds") from exc
    replies = {}
    for line in proc.stdout.splitlines():
        try:
            message = json.loads(line)
        except json.JSONDecodeError:
            continue
        if isinstance(message, dict) and "id" in message:
            replies[message["id"]] = message
    return proc, replies


def request(runner, method, params=None):
    proc, replies = exchange(runner, [
        {"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": {
            "protocolVersion": "2024-11-05", "capabilities": {},
            "clientInfo": {"name": "ask", "version": "1.0"}}},
        {"jsonrpc": "2.0", "method": "notifications/initialized"},
        {"jsonrpc": "2.0", "id": 2, "method": method, "params": params or {}},
    ])
    if proc.returncode:
        detail = proc.stderr.strip() or f"Crux exited with status {proc.returncode}"
        raise RuntimeError(detail)
    reply = replies.get(2)
    if reply is None:
        raise RuntimeError("Crux returned no reply for request id 2")
    if "error" in reply:
        raise RuntimeError("Crux JSON-RPC error: " + json.dumps(reply["error"], ensure_ascii=False))
    if "result" not in reply or not isinstance(reply["result"], dict):
        raise RuntimeError("Crux returned an invalid response for request id 2")
    return reply["result"]


def print_tools(result):
    tools = result.get("tools")
    if not isinstance(tools, list):
        raise RuntimeError("tools/list response has no tools array")
    effective_defaults = {
        "scip_map": {"ref_limit": 5},
        "scip_find": {"limit": 10},
        "scip_callers": {"depth": 1, "limit": 10},
        "scip_refs": {"limit": 10},
    }
    for tool in tools:
        if not isinstance(tool, dict) or not isinstance(tool.get("name"), str):
            raise RuntimeError("tools/list response contains an invalid tool")
        schema = tool.get("inputSchema", {})
        if not isinstance(schema, dict):
            raise RuntimeError(f"invalid input schema for {tool['name']}")
        props = schema.get("properties", {})
        if not isinstance(props, dict):
            raise RuntimeError(f"invalid properties schema for {tool['name']}")
        required = set(schema.get("required", []))
        args = []
        for name, spec in props.items():
            if name == "project_root":
                continue
            label = f"{name}{'*' if name in required else ''}"
            default = effective_defaults.get(tool["name"], {}).get(name, spec.get("default"))
            if default is not None:
                label += f"={default}"
            elif name not in required:
                label += "?"
            args.append(label)
        print(f"{tool['name']}  " + ", ".join(args))
        if tool.get("description"):
            print("  " + tool["description"])
    print("* required; ? optional; project_root is injected automatically")


def sync_index():
    source = "index.scip"
    target = ".scip-nav/index.scip"
    if not os.path.isfile(source):
        raise RuntimeError("index.scip missing — run: docker compose run --rm scip-java")
    if not os.path.isfile(target) or not files_equal(source, target):
        os.makedirs(os.path.dirname(target), exist_ok=True)
        temporary = None
        try:
            with tempfile.NamedTemporaryFile(dir=os.path.dirname(target), delete=False) as output:
                temporary = output.name
                with open(source, "rb") as input_file:
                    shutil.copyfileobj(input_file, output)
            os.replace(temporary, target)
        finally:
            if temporary and os.path.exists(temporary):
                os.unlink(temporary)


def files_equal(left, right):
    if os.path.getsize(left) != os.path.getsize(right):
        return False
    with open(left, "rb") as first, open(right, "rb") as second:
        while True:
            a, b = first.read(1024 * 1024), second.read(1024 * 1024)
            if a != b:
                return False
            if not a:
                return True


def main(argv, runner):
    if not argv or argv[0] in ("-h", "--help", "help", "--list", "list"):
        result = request(runner, "tools/list")
        print_tools(result)
        return 0
    if len(argv) > 2:
        raise RuntimeError("usage: tools/crux/ask.py <tool> ['<json-args>'] | --list")
    tool = argv[0]
    try:
        args = json.loads(argv[1]) if len(argv) == 2 else {}
    except json.JSONDecodeError as exc:
        raise RuntimeError(f"invalid JSON arguments: {exc}") from exc
    if not isinstance(args, dict):
        raise RuntimeError("arguments must be a JSON object")
    if "project_root" in args:
        raise RuntimeError("project_root is injected automatically; omit it")
    sync_index()
    defaults = {
        "scip_map": {"ref_limit": 5},
        "scip_find": {"limit": 10},
        "scip_callers": {"depth": 1, "limit": 10},
        "scip_refs": {"limit": 10},
    }
    for key, value in defaults.get(tool, {}).items():
        args.setdefault(key, value)
    args["project_root"] = os.getcwd()
    result = request(runner, "tools/call", {"name": tool, "arguments": args})
    if result.get("isError"):
        detail = "".join(c.get("text", "") for c in result.get("content", []) if c.get("type") == "text")
        raise RuntimeError(detail or "Crux tool returned isError")
    content = result.get("content")
    if not isinstance(content, list):
        raise RuntimeError("Crux tool response has no content array")
    texts = []
    for item in content:
        if not isinstance(item, dict):
            raise RuntimeError("Crux tool response contains invalid content")
        if item.get("type") == "text":
            if not isinstance(item.get("text"), str):
                raise RuntimeError("Crux tool response contains invalid text content")
            texts.append(item["text"])
    if not texts or not "".join(texts).strip():
        raise RuntimeError("Crux tool response contains no text")
    print("".join(texts))
    return 0


if __name__ == "__main__":
    runner = os.environ.get("CRUX") or "crux"
    os.chdir(Path(__file__).resolve().parents[2])
    try:
        if not shutil.which(runner):
            raise RuntimeError("Crux not on PATH — run: tools/crux/install.sh")
        sys.exit(main(sys.argv[1:], runner))
    except (RuntimeError, OSError) as exc:
        print(f"crux: {exc}", file=sys.stderr)
        sys.exit(1)
