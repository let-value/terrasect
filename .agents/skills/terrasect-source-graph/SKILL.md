---
name: terrasect-source-graph
description: Navigate Terrasect's Kotlin and Java source dependencies, symbol references, cross-file impact, and cyclic type-dependency components using SCIP, Crux, and bounded graph queries. Use for shared API changes, refactors, or unfamiliar code paths; use the bytecode skill for actual Minecraft method invocation and mixin lifetime.
---

Use source evidence to scope a change; do not infer a runtime path from references or treat graph shape as a defect. Start at the repository root. Read the tool selection in [docs/CODE_INTELLIGENCE.md](../../../docs/CODE_INTELLIGENCE.md).

## Select the smallest useful query

1. Start with `rg` for a known string, annotation, resource registration, or unindexed file. For exact cross-language symbol references use the existing `index.scip` and Crux:

   ```sh
   scip stats index.scip
   tools/crux/ask.py scip_find '{"name":"placeForcedStructures"}'
   tools/crux/ask.py scip_map '{"names":["placeForcedStructures"],"ref_limit":8}'
   tools/crux/ask.py scip_callers '{"name":"placeForcedStructures","depth":1,"limit":10}'
   ```

   Resolve overloaded names with the full symbol, verify the returned file/line against current source, and widen only when evidence is missing. `tools/crux/ask.py --list` discovers current schemas. If Crux is unavailable, `scip print --json index.scip` or `scip expt-convert index.scip --output index.db` provides the same underlying index; use a bounded query, not the whole JSON in model context.
2. For cross-file impact with known seeds, use `python3 tools/scip/context.py RegionRegistry.buildTree --depth 1 --top 8`. Increase depth only if necessary. It reports freshness, static references, and truncation; Java without embedded text is *unknown*, not fresh. Scope is common main/test, even when the indexed artifact also includes E2E. Use `rg` for other loaders/versions and E2E.
3. For cyclic type-dependency groups, use `python3 tools/scip/shape.py cycles --index index.scip`. SCCs show mutually reachable first-party main-source file dependencies. Inspect exact references with Crux before proposing a change. Do not mechanically remove an edge, infer recursion, or split a package from a count.

## Prepare the index only when needed

Check the active Stonecutter version and existing artifact coverage against the question. A successful index or matching paths alone do not prove freshness. Do not rebuild for a narrow source query. If the index is missing or stale and compiler resolution matters, run `docker compose run --rm scip-java` (pinned indexer; cleans only the scoped default projects) or `tools/scip/index.sh` with host scip-java. Install the pinned query binaries, if needed, using `tools/scip/install-cli.sh` and `tools/crux/install.sh`. Reuse caches; never delete them just to refresh an index. `tools/scip/index.sh --e2e` is supported only for active 26.2.x; under Compose pass it explicitly as `docker compose run --rm scip-java bash tools/scip/index.sh --e2e`. Other version/loader coverage must be obtained separately.

## Evidence and handoff

Give the exact symbol, relevant references with file/line, index scope/freshness/omissions, and what remains unknown. Batch compact results for workers. `scip_callers`/SCIP occurrences are static index relations, not proof of dynamic dispatch; mixin strings, callbacks, reflection and resource registrations may escape the index. For injection targets, exact call sites, or receiver lifetimes use `$terrasect-bytecode-graph` and verify proposed behavioral changes through the existing integration tests.
