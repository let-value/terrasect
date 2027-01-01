---
name: terrasect-bytecode-graph
description: Inspect Minecraft mixin target placement and executable call paths, exact JVM bytecode offsets, control flow, exceptional cleanup, and receiver-lifetime uncertainty across Terrasect's supported versions. Use for vanilla or transformed-class evidence, not routine source-only navigation.
---

Work from an exact authorized local mapped jar or actual transformed class. For tool setup, ASM 9.10.1 checksums, and full command syntax read [tools/bytecode/README.md](../../../tools/bytecode/README.md). Keep exported game classes, jars and analysis results outside the repository. Use JDK 21+ (a JDK capable of inspecting the chosen target).

## Locate and verify hooks

- Inspect source mixin declarations, active Stonecutter variants, registration JSON, and descriptors. A registration or a pseudo/optional injection is not proof of successful application. For source references use `$terrasect-source-graph`.
- Use `javap -p -s -c` (add `-v` for bootstrap handles) on the exact local artifact. For a whole-artifact call-site census, use the existing ASM tool, once per relevant target/jar:

  ```sh
  java -cp "$ASM_DIR/*" tools/bytecode/CallSites.java "$JAR" "$OWNER" "$METHOD" "$DESCRIPTOR" --limit 30
  ```

  Use `--all-descriptors` only when discovering overload coverage, `--handles` when invokedynamic/handle references matter. Check scope, declaration match, failures, truncation, and exact `bci` against disassembly. An `invokevirtual` owner is not a resolved runtime receiver; a bootstrap handle is not an invocation. Batch the compact cross-version table for workers rather than repeating scans.
- Compare actual exported transformed class(es) to vanilla when available; don't assume cached compiled classes match the current source. No runtime claim from vanilla alone.

## Fold actual paths only when useful

```sh
java -cp "$ASM_DIR/*" tools/bytecode/Cfg.java "$ARTIFACT" "$OWNER" "$METHOD" "$DESCRIPTOR" --json "$OUT/cfg.json"
python3 tools/bytecode/event-slice/slice.py "$OUT/cfg.json" --anchor '<setup regex>' --anchor '<consumer regex>' --anchor '<cleanup regex>' --json
```

Use normal CFG for branch ordering; re-run with `--implicit-exits` for a relevant cleanup/throw question. Choose anchors from actual event names; each regex must match. See [event-slice semantics](../../../tools/bytecode/event-slice/README.md). Require `complete` for a complete bounded slice; retain partial results honestly, and preserve witness provenance. ASM node indices/ordinals and source lines are not JVM BCIs. The folded block-level witnesses preserve modeled edge kinds, not feasibility, path counts, exact object identity, or guarantees across exceptional exits. Check key offsets and protected ranges with `javap`.

For unresolved receiver dispatch, first inspect the exact bootstrap handles and allocation sites. Only when those are insufficient consider the experimental SootUp Spark recipe in [tool selection](../../../docs/CODE_INTELLIGENCE.md#specialist-and-retired-tools); do not add a dependency or treat absent points-to edges as impossibility.

## Handoff

Record version, loader, mapping, exact artifact SHA, tool versions, commands, scope, BCI/descriptor, relevant branch/call edges, and unresolved dynamic/exception paths. Use existing integration tests to establish actual behavior when necessary. A possible bypass or missing edge is a question to verify, not proof of a product defect or a reason to add defensive code.
