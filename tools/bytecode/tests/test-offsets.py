import json
import os
import pathlib
import re
import subprocess
import tempfile

root = pathlib.Path(__file__).resolve().parents[1]
java_home = pathlib.Path(os.environ['JAVA_HOME']) if os.environ.get('JAVA_HOME') else None
def executable(name):
    return str(java_home / 'bin' / name) if java_home else name

def run(*args):
    return subprocess.check_output(args, text=True)

cp = str(pathlib.Path(os.environ['ASM_DIR']) / '*')
with tempfile.TemporaryDirectory() as tmp:
    tmp = pathlib.Path(tmp)
    locals_ = '\n'.join(f'int v{i} = n + {i};' for i in range(270))
    source = '''public class OffsetFixture {
      static void target() {}
      static void fixture(int n) {
        %s
        switch (n) { case 1: target(); break; case 2: target(); break; case 3: target(); break; case 4: target(); break; default: target(); }
        switch (n) { case 10: target(); break; case 1000: target(); break; default: target(); }
        Runnable r = OffsetFixture::target;
        if (v269 == 123) r.run();
      }
    }''' % locals_
    (tmp / 'OffsetFixture.java').write_text(source)
    run(executable('javac'), '-g', '-d', str(tmp), str(tmp / 'OffsetFixture.java'))
    dis = run(executable('javap'), '-p', '-c', str(tmp / 'OffsetFixture.class'))
    method = dis.split('static void fixture(int);', 1)[1]
    instructions = {int(bci): (op, rest) for bci, op, rest in re.findall(r'^[ \t]*(\d+):[ \t]+([a-z][a-z0-9_]*)[ \t]*(.*)$', method, re.M)}
    assert any(op == 'tableswitch' for op, _ in instructions.values())
    assert any(op == 'lookupswitch' for op, _ in instructions.values())
    assert any(op.endswith('_w') for op, _ in instructions.values())
    calls = run(executable('java'), '-cp', cp, str(root / 'CallSites.java'), str(tmp / 'OffsetFixture.class'), 'OffsetFixture', 'target', '()V', '--handles')
    sites = re.findall(r'^(.*) bci=(\d+) source=\S+ line=\S+ insn=(\d+) -> OffsetFixture\.fixture\(I\)V$', calls, re.M)
    expected = {bci for bci, (op, rest) in instructions.items() if op == 'invokestatic' and 'target:' in rest or op == 'invokedynamic'}
    assert {int(bci) for _, bci, _ in sites} == expected, (sites, expected)
    for kind, bci, ordinal in sites:
        bci = int(bci)
        assert int(ordinal) == sorted(instructions).index(bci) + 1
        assert instructions[bci][0] == ('invokedynamic' if 'potential handle' in kind else 'invokestatic')
    output = tmp / 'cfg.json'
    run(executable('java'), '-cp', cp, str(root / 'Cfg.java'), str(tmp / 'OffsetFixture.class'), 'OffsetFixture', 'fixture', '(I)V', '--implicit-exits', '--json', str(output))
    graph = json.loads(output.read_text())
    node_output = run(executable('java'), '-cp', cp, str(root / 'tests' / 'fixtures' / 'NodeOrdinals.java'),
                      str(tmp / 'OffsetFixture.class'), 'fixture', '(I)V')
    nodes = [int(line.split()[1]) for line in node_output.splitlines()]
    real_nodes = [i for i, opcode in enumerate(nodes) if opcode >= 0]
    assert len(real_nodes) == len(instructions)
    opcode_numbers = {'aload': 25, 'astore': 58, 'bipush': 16, 'goto': 167,
                      'iadd': 96, 'if_icmpne': 160, 'iload': 21,
                      'invokedynamic': 186, 'invokeinterface': 185, 'invokestatic': 184,
                      'istore': 54, 'lookupswitch': 171, 'return': 177,
                      'sipush': 17, 'tableswitch': 170}
    for index, (bci, (name, _)) in zip(real_nodes, sorted(instructions.items())):
        normalized = re.sub(r'_(?:w|[0-3])$', '', name) if name.startswith(('aload_', 'astore_', 'iload_', 'istore_')) else name
        opcode = 3 + int(name[-1]) if name.startswith('iconst_') else opcode_numbers[normalized]
        assert nodes[index] == opcode, (index, bci, name, nodes[index])
    expected_nodes = dict.fromkeys(range(len(nodes)))
    expected_nodes.update(zip(real_nodes, sorted(instructions)))

    def verify(graph):
        assert graph['instructionBci'] == list(expected_nodes.values())
        for block in graph['blocks']:
            assert block['startBci'] == expected_nodes[block['start']]
            assert block['endBci'] == expected_nodes[block['end']]
            for event in block['events']:
                index = event.split(':', 1)[0]
                assert graph['instructionBci'][int(index)] == expected_nodes[int(index)]
                assert '[bci=' not in event
        for edge in graph['edges']:
            assert edge['sourceBci'] == expected_nodes[edge['sourceInstruction']]

    verify(graph)
    events = [event for block in graph['blocks'] for event in block['events']]
    assert any(re.fullmatch(r'\d+: call OffsetFixture\.target\(\)V \(opcode 184\)', event) for event in events)
    assert any(re.fullmatch(r'\d+: RETURN', event) for event in events)
    import copy
    broken = copy.deepcopy(graph)
    call_offsets = [bci for bci, (op, rest) in instructions.items()
                    if op == 'invokestatic' and 'target:' in rest]
    call_node = next(index for index, bci in expected_nodes.items() if bci == call_offsets[0])
    broken['instructionBci'][call_node] = call_offsets[1]
    try:
        verify(broken)
    except AssertionError:
        pass
    else:
        raise AssertionError('perturbed mapping passed')
    broken = copy.deepcopy(graph)
    broken['instructionBci'][call_node] += 1
    try:
        verify(broken)
    except AssertionError:
        pass
    else:
        raise AssertionError('off-by-one mapping passed')
    assert any(block['startBci'] is None or block['endBci'] is None for block in graph['blocks'])
    assert any(edge['sourceBci'] is None for edge in graph['edges'])
    sliced = json.loads(run('python3', str(root / 'event-slice' / 'slice.py'), str(output),
                            '--anchor', 'RETURN$', '--anchor', r'call OffsetFixture\.target.*\)$', '--json'))
    assert sliced['complete']
    assert sliced['summaries']
    original_edges = graph['edges']
    for summary in sliced['summaries']:
        assert summary['witness']
        assert all(any(all(e[k] == edge[k] for k in ('from', 'to', 'kind'))
                       for e in original_edges) for edge in summary['witness'])
print('Offset checks against javap passed')
