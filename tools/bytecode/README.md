# JVM bytecode graph navigation

These offline, standalone ASM 9.10.1 tools complement the source index in
[Code intelligence](../../docs/CODE_INTELLIGENCE.md). They never affect the mod
or its build. Use a JDK 21 or newer, Python 3, and explicitly set `ASM_DIR` to
an existing directory containing the three exact jars below. `JAVA_HOME` takes
precedence for tests; otherwise `java` and `javac` must be on `PATH`. For direct
commands put the desired JDK on `PATH`. Java's quoted classpath wildcard works
on macOS and Linux, including paths containing spaces.

Prefer an already verified local `ASM_DIR`. If needed, obtain the public Maven
Central artifacts and check their SHA-256 values before use (the values below
identify the exact public artifacts, independently checked against the local
9.10.1 jars used for this integration):

```sh
mkdir -p "$ASM_DIR"
for artifact in asm asm-tree asm-analysis; do
  curl -fL "https://repo.maven.apache.org/maven2/org/ow2/asm/$artifact/9.10.1/$artifact-9.10.1.jar" -o "$ASM_DIR/$artifact-9.10.1.jar"
done
python3 - <<'PY'
import hashlib, os, pathlib
expected = {
    'asm': 'ed825d10ab1399c8c0cb669e688cf0c8c82629b4c8399b58352b68e92ca10fcb',
    'asm-tree': '3dfb0d5b6a106cd40b5b250e39935fbf2f927f4477546a5369a3ac609cf0506b',
    'asm-analysis': 'dede75a21306b65974ecd8f87114ff6970f09fb794157a4ca09ab25c888c2bfc',
}
for artifact, digest in expected.items():
    path = pathlib.Path(os.environ['ASM_DIR']) / (artifact + '-9.10.1.jar')
    actual = hashlib.sha256(path.read_bytes()).hexdigest()
    if actual != digest:
        raise SystemExit(f'checksum mismatch: {path}')
    print(f'{artifact}: OK')
PY
```

Run the bounded synthetic suites from the repository root:

```sh
ASM_DIR="/path/to/asm" tools/bytecode/tests/run.sh
```

No jars, game source, game classes, or generated evidence belong in the repo.
Select an authorized local input and keep exports in a temporary directory.
Get exact names and descriptors with `javap -p -s`, then quote descriptors,
which contain semicolons and sometimes `$`. These examples use a local 26.2
vanilla jar and can also accept an exported transformed `.class` for CFG:

```sh
export ASM_DIR="/path/to/asm"
JAR="/path/to/minecraft-26.2.jar"
OWNER='net.minecraft.world.level.levelgen.NoiseChunk'
CTOR='(ILnet/minecraft/world/level/levelgen/RandomState;IILnet/minecraft/world/level/levelgen/NoiseSettings;Lnet/minecraft/world/level/levelgen/DensityFunctions$BeardifierOrMarker;Lnet/minecraft/world/level/levelgen/NoiseGeneratorSettings;Lnet/minecraft/world/level/levelgen/Aquifer$FluidPicker;Lnet/minecraft/world/level/levelgen/blending/Blender;)V'
FACTORY='(Lnet/minecraft/world/level/chunk/ChunkAccess;Lnet/minecraft/world/level/levelgen/RandomState;Lnet/minecraft/world/level/levelgen/DensityFunctions$BeardifierOrMarker;Lnet/minecraft/world/level/levelgen/NoiseGeneratorSettings;Lnet/minecraft/world/level/levelgen/Aquifer$FluidPicker;Lnet/minecraft/world/level/levelgen/blending/Blender;)Lnet/minecraft/world/level/levelgen/NoiseChunk;'
javap -p -s -classpath "$JAR" "$OWNER"
java -cp "$ASM_DIR/*" tools/bytecode/CallSites.java "$JAR" "$OWNER" '<init>' "$CTOR" --limit 30
java -cp "$ASM_DIR/*" tools/bytecode/Cfg.java "$JAR" "$OWNER" forChunk "$FACTORY" --implicit-exits --json "${TMPDIR:-/tmp}/noise-cfg.json"
```

Replace `"$JAR"` in the CFG command with the path to the actual exported
transformed `NoiseChunk.class` to inspect mixin effects. Use `--dot` instead of
`--json` for Graphviz, with a different output path. Outputs overwrite their
specified files. Summary output is bounded to 30 blocks and 12 dominators;
exports contain the full graph and may be large. CallSites accepts a class file,
class directory, or jar; `--all-descriptors` replaces the exact descriptor,
`--handles` includes potential invokedynamic bootstrap handles, and `--limit`
accepts 1–200 (default 30). A partial scan exits nonzero. Counts are static
references to an exact declared owner, not runtime execution or complete
virtual dispatch. Handles are potential references, not direct calls; handles
in other constant forms and reflection are not fully modeled. Source lines can
be absent or shared. `insn` remains a one-based opcode ordinal in the caller;
`bci` is the exact zero-based JVM bytecode offset in that caller. For a
potential invokedynamic handle, `bci` identifies the containing invokedynamic,
not the target's code. CFG `start`, `end`, and `sourceInstruction` are zero-based
ASM tree indices including labels, frames, and line nodes. CFG events retain
their original strings and indices. JSON `instructionBci` maps each node index
to its offset (or null for pseudo nodes), including event indices. JSON
`startBci`, `endBci`, and `sourceBci`
correspond exactly to those indexed nodes and are null for non-opcode nodes;
they are not nearest-instruction offsets. Offsets are captured using the ASM
9.10.1 ClassReader instruction-offset hook and checked against instruction
visits/tree nodes; a mismatch fails the scan. Use `javap -c -p -s` to independently
check offsets in the same class artifact.

CFG is an approximate intraprocedural graph, not an exception proof. ASM
handler edges overapproximate protected instructions and exception types;
`--implicit-exits` splits selected potentially throwing instructions and adds
possible escaping exits. The selected opcode list is incomplete, while some
modeled exits may be impossible. A covering catch-all or typed
`java/lang/Throwable` suppresses an escaping edge at that instruction under a
conservative assumption that the handler catches the modeled throw; it may
itself throw. Narrower catches retain both handler and escaping possibilities.
Postdominators cover only modeled paths reaching an exit, exclude nontermination,
and use a virtual exit. The default omits implicit exceptional exits; a compact
normal-path graph cannot establish cleanup on exceptional paths. Inspect the
export and disassembly, and state these limitations in any finding.

## Evidence recipes for issues #81–85

Keep the exact issue, version, loader, mapping, input artifact identity/hash,
tool names and versions (ASM 9.10.1, `CallSites`, `Cfg`, JDK and `javap`),
commands, descriptors, scope, scan failures, and bounded results in the issue
or handoff. Never paste proprietary source or export files into this repo.
Read each issue for its current question before applying a recipe; issue #82 is
historical, so preserve that context rather than presenting its old observations
as current status.

1. For source questions, use the [source graph skill](../../.agents/skills/terrasect-source-graph/SKILL.md);
   report static references and index coverage.
2. For constructor or method callers, run CallSites on the exact vanilla jar
   and descriptor. Compare candidate classes using `javap -c -p -s`. ArchUnit
   can independently check architectural relationships when already available,
   but adds no required permanent dependency; distinguish its graph semantics
   from exact instruction call sites.
3. For mixin lifecycle questions, compare vanilla and actual transformed class
   with `Cfg`, first compact, then `--implicit-exits`; locate begin, work, end,
   handlers, and modeled exceptional escapes in JSON and confirm offsets using
   `javap`. Test proposed guarantees with a synthetic fixture before drawing
   conclusions. An absence of a modeled cleanup postdominator is a reason for
   investigation, not a production failure claim.
4. For dependency, reachability, or ownership questions, seed source queries
   from exact bytecode owner/method descriptors, compare the relevant scoped
   artifacts and loaders, and record unresolved dynamic calls, omitted sources,
   incomplete handlers, and any partial scan.

On the locally inspected vanilla 26.2 merged jar, CallSites scanned 10,952 class
entries with zero failures and found three direct calls to the exact NoiseChunk
constructor above: `forChunk`, `getInterpolatedNoiseValue`, and
`iterateNoiseColumn`. On one exported transformed `forChunk`, the compact graph
had one block; exception mode had 22 blocks and 11 possible exceptional exits,
with no handler edges. The modeled cleanup call did not postdominate the settings
call. The independently inspected disassembly placed begin, constructor, end,
and return at offsets 9, 63, 75, and 78 respectively. These are observations of
that particular artifact, not proof of a production failure or current builds.

The optional [event slice](event-slice/README.md) folds a CFG export around
selected event anchors and retains typed, checkable shortest witnesses.
