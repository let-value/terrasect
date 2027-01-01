import json
import os
import shutil
import pathlib
import subprocess
import tempfile

root = pathlib.Path(__file__).resolve().parents[1]
jdk = os.environ.get('JAVA_HOME')
java = str(pathlib.Path(jdk) / 'bin/java') if jdk else shutil.which('java')
javac = str(pathlib.Path(jdk) / 'bin/javac') if jdk else shutil.which('javac')
asm_dir = os.environ.get('ASM_DIR')
if not asm_dir or not java or not javac:
    raise SystemExit('Set ASM_DIR and provide JAVA_HOME or java/javac on PATH')
asm = str(pathlib.Path(asm_dir).resolve() / '*')
with tempfile.TemporaryDirectory(prefix='terrasect-cfg-') as directory:
    subprocess.run([javac, '-cp', asm, '-d', directory,
                    str(root / 'Cfg.java'), str(root / 'tests/fixtures/CfgFixture.java')], check=True)
    def run(cls, name, descriptor, *extra):
        return subprocess.run([java, '-cp', directory + ':' + asm, 'Cfg',
                               str(pathlib.Path(directory) / (cls + '.class')), cls,
                               name, descriptor, *extra], capture_output=True, text=True, check=True).stdout
    probe = pathlib.Path(directory) / 'QuoteProbe.java'
    probe.write_text('public class QuoteProbe { public static void main(String[] a) { System.out.print(Cfg.q("a\\tb\\u0001")); } }')
    subprocess.run([javac, '-cp', directory + ':' + asm, '-d', directory, str(probe)], check=True)
    quoted = subprocess.check_output([java, '-cp', directory + ':' + asm, 'QuoteProbe'], text=True)
    assert json.loads(quoted) == 'a\tb\x01'
    output = str(pathlib.Path(directory) / 'graph.json')
    run('CfgFixture', 'branchFinally', '(ZZ)I', '--json', output)
    graph = json.loads(pathlib.Path(output).read_text())
    events = [event for block in graph['blocks'] for event in block['events']]
    assert any('produce' in event for event in events)
    assert any('consume' in event for event in events)
    assert sum('cleanup' in event for event in events) >= 2
    assert any(edge['kind'] == 'exception' for edge in graph['edges'])
    assert any(edge['label'].endswith('target') for edge in graph['edges'])
    assert any(edge['label'].endswith('fallthrough') for edge in graph['edges'])
    assert any('ATHROW' in event for event in events)
    def graph_for(name):
        run('CfgFixture', name, '()V', '--implicit-exits', '--json', output)
        return json.loads(pathlib.Path(output).read_text())
    def blocks_with(graph, text):
        return [b['id'] for b in graph['blocks'] if any(text in e for e in b['events'])]
    def reaches_exit_without(graph, start, excluded):
        pending, seen = [start], set(excluded)
        while pending:
            node = pending.pop()
            if node in seen: continue
            if node == graph['virtualExit']: return True
            seen.add(node)
            pending.extend(e['to'] for e in graph['edges'] if e['from'] == node)
        return False
    graph = graph_for('unguarded')
    begin = blocks_with(graph, '.begin(')[0]
    callee = blocks_with(graph, '.callee(')[0]
    cleanup = blocks_with(graph, '.cleanup(')[0]
    assert cleanup not in graph['blocks'][begin]['postdominators']
    assert cleanup not in graph['blocks'][callee]['postdominators']
    assert any(e['from'] == callee and e['kind'] == 'exceptional-exit' for e in graph['edges'])
    graph = graph_for('guarded')
    callee = blocks_with(graph, '.callee(')[0]
    cleanups = blocks_with(graph, '.cleanup(')
    assert len(cleanups) == 2
    assert all(x not in graph['blocks'][callee]['postdominators'] for x in cleanups)
    assert not reaches_exit_without(graph, callee, cleanups)
    assert not any(e['from'] == callee and e['kind'] == 'exceptional-exit' for e in graph['edges'])
    assert any(e['from'] in cleanups and e['kind'] == 'exceptional-exit' for e in graph['edges'])
    graph = graph_for('caughtThrow')
    throws = blocks_with(graph, 'ATHROW')
    assert any(any(e['from'] == b and e['kind'] == 'exception' for e in graph['edges']) and
               not any(e['from'] == b and e['kind'] == 'exceptional-exit' for e in graph['edges']) for b in throws)
    graph = graph_for('typedCatch')
    callee = blocks_with(graph, '.callee(')[0]
    assert {e['kind'] for e in graph['edges'] if e['from'] == callee} >= {'exception', 'exceptional-exit'}
    graph = graph_for('throwableCatch')
    callee = blocks_with(graph, '.callee(')[0]
    assert any(e['from'] == callee and e['kind'] == 'exception' and e['label'] == 'java.lang.Throwable' for e in graph['edges'])
    assert not any(e['from'] == callee and e['kind'] == 'exceptional-exit' for e in graph['edges'])
    dot = str(pathlib.Path(directory) / 'graph.dot')
    run('CfgFixture', 'branchFinally', '(ZZ)I', '--dot', dot)
    assert 'style=dashed' in pathlib.Path(dot).read_text()
    run('CfgFixture', 'unguarded', '()V', '--dot', dot, '--implicit-exits')
    assert 'exceptional-exit' in pathlib.Path(dot).read_text()
    assert 'No code' in run('CfgFixture$NoCode', 'absent', '()V')
    run('CfgFixture', '<init>', '()V')
print('CFG fixture checks passed')
