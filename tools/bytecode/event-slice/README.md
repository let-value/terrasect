# Optional event slice

This offline diagnostic folds a Cfg JSON graph around entry, virtual exit and
blocks matching the repeated `--anchor` event regular expressions. Each regex
must match. All events in a retained block remain in order; a block edge does
not identify where within the block an event completed.

When an input includes Cfg's exact `instructionBci` array, retained events
carry an `eventBci` map (ASM node index to zero-based JVM byte offset) in JSON;
text adds `[bci=N]` to those events. Regex matching always uses the original
event strings, including end anchors. Old inputs without offset metadata
work unchanged. Block-level witness edges remain structural: there may be
multiple bytecode instructions for one block-to-block edge, so the slicer
does not invent a unique edge offset. Use the full CFG for exact edge sources.

```sh
python3 tools/bytecode/event-slice/slice.py tools/bytecode/event-slice/fixture.json --anchor setup --anchor consume --anchor cleanup --json
python3 -m unittest discover -s tools/bytecode/event-slice -v
```

For each anchor, breadth-first search stops at the next anchor, including a
return to itself. Paths are grouped by destination and set of edge kinds, with
one shortest original-edge witness per group. Sorted adjacency makes ties
deterministic. Normal, handler (`exception`), escaping (`exceptional-exit`),
and return (`normal-exit`) edges remain distinct. Witnesses do not count paths
or identify every escape site. Composing summaries does not prove their paths
are feasible together. `collapsed_cycles` lists cyclic components of the
non-anchor subgraph, including unreachable ones; it does not prove termination.

Defaults bound the input to 5,000 blocks and 30,000 edges, and the output and
search to 30 anchors, 100,000 globally discovered states (including each source
state), 100 summaries, and 5,000 total witness edges. The options
`--max-anchors`, `--max-states`, `--max-summaries`, and `--max-witness-edges`
accept positive overrides up to hard maxima of 128, 500,000, 1,000, and 20,000
respectively. An anchor limit violation is an error (exit 2); select fewer
anchors or use a bounded override. Other limit violations return a partial
result (exit 1), with `complete: false` and the stopping limit and source in
`truncation`. Remaining sources and pathways have not been fully explored;
inspect the original CFG or retry with a bounded override. Exit 0 means the
search completed, and exit 2 also covers invalid input. Limits and counts are
included in JSON; text output reports completion and truncation.

Entry must be a block, virtualExit a distinct synthetic integer ID, and exit
edges must lead to virtualExit. The tool does not rewrite graphs or infer
runtime execution, interprocedural behavior, cleanup guarantees, or exact path
counts. CFG exception edges remain approximate, as described in the parent
[bytecode README](../README.md).

For a real allocation-lifetime investigation, choose anchors for the setup,
consumer and cleanup invocations in an exported transformed-class CFG. For
example, in the historical NoiseChunk case ([#82](https://github.com/let-value/terrasect/issues/82)):

```sh
python3 tools/bytecode/event-slice/slice.py forChunk.json \
  --anchor beginChunkCreation --anchor 'NoiseChunk\.<init>' \
  --anchor endChunkCreation --json
```

Compare the result against the full method and `javap -c -p -s`: a summary
that reaches the virtual exit without the cleanup block is evidence of a
modeled bypass, not proof that an exception is reachable in production.
Names are historical examples; use current equivalents after checking the
actual transformed artifact.
