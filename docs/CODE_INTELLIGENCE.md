# Code intelligence

Use graph evidence when it clarifies a dependency or executable path. Use the
existing integration tests for behavior. A graph is not an instruction to refactor.

## Agent skills and tool routing

The repository-local skills in `.agents/skills/` are the entrypoints. They contain
the commands, setup, evidence requirements, and limitations. Start with the
smallest relevant query; batch a single caller census per mapped version and
share compact results with workers.

| Tool | Status | Use |
|---|---|---|
| `rg`, `javap` | Core | Source search and exact instructions/descriptors |
| SCIP/scip-java, `scip` CLI | Core | Compiler-derived symbol references; active version index |
| Crux (`tools/crux/ask.sh`) | Selective | Small exact caller/reference navigation over SCIP |
| `tools/scip/context.py` | Selective | Ranked bounded cross-file source context |
| `tools/scip/shape.py cycles` | Selective | Actual first-party type-dependency SCCs and internal edges; no cut recommendations |
| ASM `CallSites`, `Cfg`, event slice | Core for bytecode questions | Invocation census, control-flow ambiguity, exact JVM BCIs, bounded typed witnesses |
| detekt | Quality gate | Kotlin static checks, not graph or runtime analysis |
| `ast-grep` | Optional | AST-shape searches; not compiler resolution |
| `tools/scip/insights.py` | Diagnostic only | Exploratory hub/seam and unreferenced-type candidates; not a deletion/refactor oracle |

- [Source graph skill](../.agents/skills/terrasect-source-graph/SKILL.md): SCIP,
  Crux, bounded ranked context and SCC inspection.
- [Bytecode graph skill](../.agents/skills/terrasect-bytecode-graph/SKILL.md):
  cross-version mixin placement, exact calls, CFG and lifecycle analysis.
  [Bytecode reference](../tools/bytecode/README.md) contains pinned ASM setup,
  exact syntax and artifact/exception limitations.

The tested active-version indexer is scip-java 0.14.2 (JDK 25); `scip` v0.10.0
and Crux v0.12.0 have pinned install scripts. The default `docker compose run --rm scip-java` builds `index.scip` for the active common main/test sources.
Only refresh when needed: a nonempty index, or a matching path count, does not
prove freshness or full coverage. The source skill explains the E2E option and
fallback for missing tools. Never commit game artifacts or private query outputs.

## Why this selection

Small, actual Terrasect dogfood comparisons found useful evidence without a
universal token/quality advantage:

- Ranked context on a cross-file registry task reduced aggregate input by about
  33% (Terra) and 28% (Luna); exact local biome-key search needed no graph.
- SCC context on two real type cycles helped Luna use about 50% fewer aggregate
  input tokens; Terra was unchanged. Both correctly declined speculative cycle
  breaking. Keep SCC membership and actual edges, not heuristic feedback-arc
  cuts, layering/community guesses, or duplicated mutual-cycle reports.
- Whole-jar bytecode census verified actual hooks across all five mapped versions.
  Repeating raw queries made Luna use about 40% more aggregate input than
  ordinary navigation, so let a manager collect compact evidence once. Fold
  CFGs only when control flow is genuinely hard to read.

These observations are task-specific, not general performance or billing claims.

## Specialist and retired tools

| Tool | Disposition and reason |
|---|---|
| SootUp 4.0.0 Spark | Specialist opt-in for a concrete unresolved receiver question. CHA/RTA confused two lambda receivers; CHA-seeded Spark separated them on a fixture and transformed 26.2 candidate. It also missed known mod callback paths with unseeded external receivers. Never infer runtime absence. Exact recipe: [#82](https://github.com/let-value/terrasect/issues/82#issuecomment-8275103582), [#86](https://github.com/let-value/terrasect/issues/86#issuecomment-8275103959). No repo dependency. |
| WALA 1.9.0 | Deferred. Correct synthetic 0/0-1-CFA receiver separation; real graph reached 40k-node cap. |
| Joern 4.0.722 | Deferred. Parsed JVM25 and found real argument/return flows, but missed the known captured Supplier allocation path in a fixture and transformed class; no demonstrated agent gain. |
| Glean | Retired. Old 3.12 GB amd64 demo discarded 17.3% of converted facts; no unique benefit. Original wrapper/service and exact recipe: [6f673d9](https://github.com/let-value/terrasect/tree/6f673d98313f4d0d08e79055703bb17e6a56590d). Local caches and volumes are not deleted. |
| ArchUnit, kotlin/LSP and other alternatives | Investigate separately only for a concrete gap. Existing tools are sufficient for routine work. |

The [pre-consolidation evaluation and recipes](https://github.com/let-value/terrasect/blob/2099dfd0cebd9a92a21f596709e106ebd533788a/docs/CODE_INTELLIGENCE.md)
retain exact historical tool names, commands, measurements and caveats. Revisit a
retired approach in an isolated experiment only when it offers unique value.

## Quality gate

Run `./gradlew detekt` after relevant Kotlin changes. The official Gradle plugin
is pinned in `gradle/libs.versions.toml` and configured in `stonecutter.gradle.kts`;
`config/detekt/detekt.yml` documents deliberate exclusions matching project style.
The baseline ratchet in `config/detekt/baseline.xml` prevents new findings; do not
regenerate it routinely. detekt checks first-party Kotlin sources, including E2E
and compatibility sources; report files are in `build/reports/detekt/`.
Use the existing integration suite and tests appropriate to the actual change.
