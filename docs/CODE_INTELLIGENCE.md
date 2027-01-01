# Code Intelligence & Quality Tooling

Structural insight and quality gates for Terrasect. Compiler-derived references
and static quality checks are the core workflow; optional tools must earn their
operating cost on concrete tasks.

| Layer | Question | Tool |
|---|---|---|
| Local navigation (default) | Known names, errors, and narrow source paths | `rg` / source inspection |
| Semantic index (core) | Where is X defined; which files reference it | [SCIP](https://scip-code.org): `scip-java` indexer (Docker Compose) + `scip` CLI (host) |
| Quality analysis (core) | Enforceable source defects, baseline-ratcheted CI | [detekt](https://detekt.dev) via the Gradle plugin |
| Structural query/rewrite (selective) | Find/rewrite code by AST shape | `ast-grep` on dev machines; no repository dependency |
| Agent navigation (selective) | Narrow symbol references, callers, dead exports | Crux MCP tools over the same index (`tools/crux/ask.sh`) |
| Ranked cross-file impact (selective) | Bounded source evidence around exact symbol seeds | `tools/scip/context.py` |
| JVM bytecode (selective) | Exact invocation, transformed control flow and folded event witnesses | ASM `CallSites`, `Cfg`, event slice, and `javap` ([recipes](../tools/bytecode/README.md)) |
| Code-facts DB & graph UI (optional legacy experiment) | Entity-level Angle queries; browsable architecture graph | Glean via the `glean-legacy` Compose profile; Crux already exports graph HTML |

A SCIP index is navigation, not judgment: it never says a method is too complex.
detekt is judgment without resolution: it can't answer "who calls this". Use
both — the index to scope a refactor, detekt to measure it.

---

## 1. SCIP semantic index

The indexer runs through Docker Compose (root `compose.yaml`); the query CLI
is a dependency-free static Go binary installed on the host:

```sh
docker compose run --rm scip-java     # builds index.scip at the repo root
tools/scip/install-cli.sh             # installs the pinned `scip` query CLI
```

The `scip-java` service (image pinned to `0.14.2`, JDK 25) runs
`tools/scip/index.sh`, which scopes the index to the active development
version — `:common:<active>:testClasses`, with
`<active>` read from `stonecutter.gradle.kts`. The same script works on a host
with `scip-java` on PATH. The service keeps its Gradle home in the
`scip-gradle-home` volume so the Minecraft/Fabric dependency graph downloads
once instead of on every run (the image's documented default otherwise). The
first run is slow — cold volume plus clean compile; later runs reuse dependencies.

`tools/scip/index.sh --e2e` also indexes the E2E GameTest source set, supported
only when the active version is `26.2.x`. In Compose, run
`docker compose run --rm scip-java bash tools/scip/index.sh --e2e`.
Set `SCIP_MAX_WORKERS` to a positive integer to change the default of two Gradle
workers. For a custom scope, pass Gradle tasks and options to the script instead
of `--e2e`; custom tasks are forced to rerun. Run any necessary clean separately:
explicit clean tasks are rejected, and custom tasks must not depend on clean.

How indexing works: `scip-java index` injects a Gradle init script that
attaches a SCIP javac plugin and dumps a source/classpath config after each
Kotlin compile task; the configs are then indexed in-process with the Kotlin
Analysis API. The init script hooks `allprojects`, so Stonecutter's
version-qualified projects are covered — validated: the `scipKotlinConfigs`
task fires for main and test compiles and all shards aggregate into
`index.scip`. A separate Gradle invocation cleans the selected default projects
before indexing, and the indexed build disables the build and configuration
caches. This matters
for E2E: configuration generates GameTest sources under `build/processed`,
which a clean in the same invocation would delete. Each run uses a fresh target
root and temporary output; failure or missing/empty output preserves the previous
index, which is replaced only after success. A nonempty index is not proof that
all intended sources were indexed. `buildSrc` gets indexed as a side effect (including
generated DSL accessors — filter those out at query time by `relative_path`).

### Querying

The `scip` CLI reads `index.scip` in place — no container needed for queries.
Upstream publishes no container image for it (verified 2026-12: no ghcr repo
exists, and Docker Hub `scip*` hits are the unrelated SCIP optimization
solver), so a query service would mean maintaining a custom image for a static
binary; the host path is simpler and works offline once installed.

```sh
scip stats index.scip
scip lint index.scip
scip print --json index.scip > index.json
scip expt-convert index.scip --output index.db
sqlite3 index.db "SELECT ..."
```

`scip lint` "no matching SymbolInformation" errors for external
(Minecraft/Gradle API) symbols may be unresolved dependencies. Investigate
first-party errors against the index and source before deciding whether they
are defects; `PresetIdHolder` is one known first-party lint report whose exact
definition is present. Do not blanket-suppress these diagnostics.

For SQL over the index, convert to SQLite first (`index.db`, git-ignored).
Tables: `documents` (path, text), `global_symbols` (symbol, display_name,
kind), `chunks` (line ranges + opaque occurrence blobs), `mentions`
(symbol ↔ chunk). Verified queries:

```sql
-- Find symbols by name
SELECT symbol, display_name, kind FROM global_symbols
WHERE symbol LIKE '%Traverser%' LIMIT 20;

-- Which documents mention a symbol (cross-file references)
SELECT DISTINCT d.relative_path
FROM mentions m
JOIN global_symbols s ON s.id = m.symbol_id
JOIN chunks c ON c.id = m.chunk_id
JOIN documents d ON d.id = c.document_id
WHERE s.symbol LIKE '%terrasect/generation/Traverser#%';
```

The original common-scope JSON index contains 10,581 definition occurrences
with `symbol_roles=1` and 61,956 occurrences whose omitted role defaults to
0. The SQLite conversion stores role 1 and role 0 on deduplicated chunk
mentions (7,563 and 23,796 rows in that snapshot, not occurrence counts).
These encoded roles do not establish that an occurrence is a method call.
For exact positions, use the JSON dump (`occurrences[].TypedRange` carries
line/character ranges):

```sh
jq -r '.documents[] as $d | $d.occurrences[]?
       | select(.symbol | contains("cache/RegionsCache#"))
       | "\($d.relative_path):\(.TypedRange.SingleLineRange.line // .TypedRange.MultiLineRange.startLine // "?")"' index.json
```

### Structural insights

`tools/scip/insights.py` runs four structural analyses over `index.scip` (or
a JSON dump supplied with `--index index.json`). It uses exact symbol IDs in
`documents[].symbols` to determine owners, and occurrences in other documents
as cross-file mentions. Only `common/src/main` and `common/src/test` Kotlin and
Java sources are included. Ambiguous and missing owners are counted and excluded
from edges; no filename guesses are made. Coverage and unique directed file-edge
counts appear in every mode, along with indexed document counts and a path-only
comparison against checked-out common sources. Missing paths indicate partial
coverage; this does not verify index freshness or cover generated and other-loader
sources. These mentions are type references, not method calls. The former `--db`
option was intentionally replaced by `--index`; `index.db` remains available for
SQL queries described above.

```sh
python3 tools/scip/insights.py all --index index.scip  # hubs + seams + cycles + dead candidates
python3 tools/scip/insights.py cycles    # mutual file dependencies only
python3 tools/scip/insights.py dead      # zero-external-reference type candidates
```

- **hubs** — most-depended-upon files (refactor leverage and blast radius)
- **seams** — highest fan-out files (where change ripple originates)
- **cycles** — mutual file dependencies (layering violations; the known root
  cause is `Strategy.kt` ↔ its five concrete strategies — the factory lives in
  the interface's file)
- **dead** — first-party types with zero external references; companions,
  mixins, test sources, and containers with referenced nested members are
  filtered — still candidates, not verdicts (reflection stays invisible)

Cross-reference with detekt: files appearing in both detekt's debt list and
insights' seams (e.g. `TerrasectToml*`) are the strongest refactor targets.

### Shape solver

`tools/scip/shape.py` provides exploratory graph summaries (stdlib only) over
the same dependency graph:

```sh
python3 tools/scip/shape.py all --index index.scip  # cycles + layers + clusters + hubs
python3 tools/scip/shape.py cycles    # SCCs + heuristic intra-SCC suggestions
python3 tools/scip/shape.py layers    # SCC condensation tiers
python3 tools/scip/shape.py clusters  # exploratory communities (modularity Q)
```

- **cycles** — Tarjan SCC + bounded greedy heuristic suggestions restricted to
  edges inside cyclic components; these are review prompts, not prescriptions
- **layers** — longest-path tiers in the SCC condensation DAG; all edges
  between components are retained and point toward lower tiers
- **clusters** — label propagation + modularity communities; exploratory
  groupings that do not prescribe package moves
- **hubs** — fan-in concentration (facade/split candidates)

Graph = first-party main sources only; edge A→B = "A mentions a type symbol
defined in B". Shape reports its main-only edge count; ownership coverage and
the full edge count include main and test sources. The graph includes indexed
main-source paths only and excludes test paths. Intra-component suggestions are
heuristic, not a proven minimum, and communities are exploratory.

### Agent navigation: Crux

Crux is a single Rust binary speaking MCP over the same `index.scip`,
returning compact, token-budgeted navigation answers — the in-session layer
for agents. Install once, then query through `ask.sh` (which syncs
`.scip-nav/index.scip`, injects `project_root`, and runs the server with
`--profile full`):

```sh
tools/crux/install.sh                        # pinned v0.12.0, SHA256SUMS-verified
tools/crux/ask.sh scip_map '{"names":["Traverser"]}'
tools/crux/ask.sh scip_callers '{"name":"floodBounds","depth":2}'
tools/crux/ask.sh scip_dead '{"path_prefix":"common/","limit":30}'
tools/crux/ask.sh scip_architecture '{"scope":"common/src/main/kotlin/terrasect/definition","direction":"incoming"}'
tools/crux/ask.sh --list                 # actual tool names, schemas, required/optional args
```

`ask.sh --help` is the same schema listing. The wrapper gets it from Crux's
MCP `tools/list`, marks required arguments with `*`, optional arguments with
`?`, and shows effective wrapper defaults. `project_root` is injected; don't pass it.
Initial `scip_map`, `scip_find`, and `scip_callers` requests are bounded to 5
references, 10 candidates, depth 1 / 10 callers, and 10 `scip_refs` results.
Supply `ref_limit`, `limit`, `depth`, and `offset` explicitly to widen or page results.
The wrapper reports RPC errors, tool errors, missing replies, and process
failures with a nonzero exit status.

Useful first queries: `scip_find` searches symbol names (for example
`tools/crux/ask.sh scip_find '{"name":"Traverser"}'`); `scip_map` maps one
or more names and shows bounded references (for example
`tools/crux/ask.sh scip_map '{"names":["Traverser"]}'`); `scip_callers`
shows callers with an explicit depth and result limit (for example
`tools/crux/ask.sh scip_callers '{"name":"floodBounds","depth":2,"limit":20}'`).
Help/list uses Crux directly and works before an index is built; queries
require root `index.scip`, which is copied into `.scip-nav/` by content before
the server runs.

Agent workflow: use `rg`/lexical search first for text or an unindexed file
(for example E2E tests). For indexed runtime code, seed graph queries from a
known symbol found in source, then use `scip_find`/`scip_map`/`scip_callers`
with the exact symbol name and a small bound. Check the returned file and line
against source before editing; expand limits or page with `offset` only when
the answer needs more evidence. SCIP references and callers are static index
relationships, not proof of dynamic dispatch or runtime calls.

Fast protocol checks (no index, service, or installed dependency required):

```sh
python3 -m unittest tools/crux/test_ask.py
```

For humans: `crux architecture . --index index.scip --output .crux/architecture`
writes an interactive `graph.html`, `GRAPH_REPORT.md`, and the complete
`graph.json` (298 modules / 738 dependency edges on this repo).

Verified caveats:
- `scip_dead` lists mixins as dead — they are referenced through annotation
  strings and resources, invisible to SCIP; cross-check against
  `insights.py dead`, which filters those classes. Always pass `path_prefix`
  (`common/`) to skip buildSrc generated-source noise.
- Package/boundary grouping degenerates on Kotlin (scip-java emits no
  maven-style package ids) — boundary enforcement stays with detekt/shape.py.
- The report's coverage section quantifies excluded references (unknown /
  ambiguous / malformed); read it before treating absent evidence as absent
  usage.
- Its cycle view (symbol-level granularity) can find more SCCs than
  `shape.py` (file-level): Crux reports them at symbol granularity.

### Optional ranked context for cross-file impact

Use lexical search for a precise local error or known textual call site. For
a broader change involving several related types or methods, try a compact
ranked context query before widening raw graph results:

```sh
python3 tools/scip/context.py RegionRegistry.buildTree --top 8
python3 tools/scip/context.py HeightConstraints CompiledNoiseRegistry --depth 2
python3 -m unittest discover -s tools/scip/tests
```

Exact qualified names or full SCIP IDs avoid accidental overload resolution;
the output labels indexed source freshness and truncated candidate/frontier
counts, and supplies file/line evidence for selected static **references**.
It covers common main/test only, even when the index includes E2E; use source
search for E2E, other versions/loaders, and unindexed sources. Java documents
without indexed text have unknown freshness. The ranking is heuristic, not
exhaustive callers or runtime proof. Inspect source and use Crux or lexical
search for omitted or ambiguous evidence.

On a six-run registry impact pilot (Terra/Luna, raw search vs Crux vs ranked
context), ranked context reduced aggregate input by about 33% and 28%
respectively versus raw search; both found relevant callers and the correct
reentrant-cycle semantics. On a precise biome-key repair task, the graph
conditions cost more and normal search was sufficient. Use the tool only when
the task benefits from cross-file context; these small pilots are not a
general efficiency or correctness guarantee.

### Optional legacy code-facts DB: Glean

Glean (Meta) stores SCIP-derived facts in a queryable database with the Angle
query language and a Hyperlink web UI. A repeat offline probe on the pinned
2024-06 amd64 demo image imported the filtered Terrasect facts and returned
reference facts. It has not demonstrated a navigation advantage over direct
SCIP/SQLite or Crux in the Terra/Luna task trials. Do not start it as an agent
prerequisite; it is an explicit manual experiment:

```sh
tools/glean/install.sh        # build scip_to_glean from a pinned commit (once)
tools/glean/refresh.sh        # index.scip -> convert -> schema-filter -> .glean-cache/
docker compose --profile glean-legacy up -d glean # optional UI at http://localhost:8888
```

Query the running instance:

```sh
docker compose --profile glean-legacy exec glean glean --service localhost:12345 stats --db terrasect/0 --per-predicate
docker compose --profile glean-legacy exec glean glean --service localhost:12345 query --db terrasect/0 --limit 5 \
  'scip.SymbolName { symbol = S, name = "Traverser" }; scip.Reference { symbol = S }'
```

Verified caveats: the image predates the current converter output, so
`refresh.sh` filters facts to the image schema (dropping `IsImplementation`, `EnclosingRange`,
`EnclosingSymbol` and `SymbolSignature` among other facts — ~17% total); the image is
amd64-only (emulated); the DB lives in the `glean-db` named volume and
reloads whenever `.glean-cache/facts2.json` changes; Hyperlink's `--repo`
takes the bare name (`terrasect`, no `/0`). A reload currently deletes the old
derived database before loading the new one; a failed reload leaves no usable
previous database. Preserve any existing volume if retiring the experiment.

### Third-party consumers (evaluated 2026-12)

- **dora** (`butttons/dora`) — **NO-GO**: frozen at v2.0.0 (2026-03, GitHub
  and npm alike); its parser requires pre-`TypedRange` occurrence ranges and
  cannot read scip-java 0.14.x output; its tree-sitter layer ships no Kotlin
  grammar. Re-evaluate only if maintenance resumes with TypedRange support.
- **Glean** (`facebookincubator/Glean`, Meta) — **optional legacy experiment** (initially evaluated 2026-12;
  re-evaluated 2027-01; see above): local code-facts
  DB + Angle query language + Hyperlink web UI, consuming SCIP via
  `scip_to_glean`. Proven end-to-end on this repo's index:
  317K facts → 262K after schema filtering → DB with 61,956 `scip.Reference`,
  10,581 `scip.Definition` (+ derived `*Location` facts), 5,915 KDoc facts;
  live Angle joins resolve references to exact file:line:col, and Kotlin/Java
  are first-class language labels. Caveats: the only public image is the
  2024-06 amd64 `demo` (upstream image pipeline failing since — all weekly
  runs red), so facts must be filtered to its older schema (loses
  `IsImplementation`/`EnclosingSymbol`/`SymbolSignature`); the converter must
  be built from source (edition-2024 patch); queries run through a local
  glean-server + Hyperlink UI. Re-evaluate if upstream rebuilds the image or
  building the current stack becomes tractable.
- **scip-query** (`PlunderStruck/scip-query`) — **NO-GO** for this repo:
  SCIP-native and agent-focused (evidence packets, diff-impact, architecture
  rules, co-change mining), but Kotlin is a text-parsing fallback tier (no
  scip-java integration), it builds its own index instead of consuming ours,
  and it is 7★/npm-only/last-push 2026-10. Its concept catalog is the harvest
  list for `tools/scip`: diff-impact, policy rules, co-change.
- **Ariadne** (`simonrueba/ariadne`) — **NO-GO** as a tool (0★, TypeScript,
  last push 2026-03) but a design reference for an enforcement gate: coupling
  growth, new cycles, stale index, public-API growth, and boundary violations
  checked against SCIP diffs.
- **Crux** (`pedr0v/crux`) — **adopted 2026-12** as the agent navigation
  layer (see above): Rust MCP server reading `index.scip` directly (9★, last
  push 2026-10).
- **rewrite-kotlin** (`openrewrite/rewrite-kotlin`) — dormant since 2025-03
  (core OpenRewrite is active): the type-aware rewrite layer stays
  agent-executed for Kotlin until that module resumes.
- Rejected at first screen: ariadne-graph (TS/Python-centric, 2★), codegraph
  (no license), codeintel (NebulaGraph stack, tree-sitter-primary),
  repowise/depwire/sem (own indexes, not SCIP consumers).
- **JohT/code-graph-analysis-pipeline** — viable one-shot deep audit: ingests
  `scip print --json` into Neo4j for 200+ reports, MFAS cycle ranking, and ML
  anomaly detection. Heavy stack; Kotlin path not explicitly documented.
- **Sourcegraph** — the full navigation/search platform on SCIP; a 5–6
  container stack, disproportionate for a single-repo mod.

The index is a snapshot: rebuild with `docker compose run --rm scip-java`
after large refactors or when queries return stale results. The default covers
common main and test sources for the active version, not the entire version
matrix. E2E indexing can report generated paths under
`e2e/versions/26.2.x/build/processed/gametest-client/kotlin/`; these are build
outputs and may differ from tracked originals after preprocessing. Do not map
them to tracked paths without checking their contents for the version in use.

### Version pins & re-verification

- Indexer image: `compose.yaml` pins `ghcr.io/scip-code/scip-java:0.14.2`.
  Check tags/digests with
  `docker buildx imagetools inspect ghcr.io/scip-code/scip-java:<tag>`.
- Query CLI: `tools/scip/install-cli.sh` pins `SCIP_CLI_VERSION=v0.10.0` and
  verifies the release `.sha256` before installing. Releases:
  <https://github.com/scip-code/scip/releases>.
- Host-side alternative (no Docker):
  `cs bootstrap --assembly -o <bindir> org.scip-code:scip-java:<latest> --main org.scip_code.scip_java.ScipJava`
  (latest: <https://repo1.maven.org/maven2/org/scip-code/scip-java/>), then
  run `tools/scip/index.sh` and the `scip` CLI directly.

---

### Optional Minecraft bytecode navigation

For exact static call sites and approximate intraprocedural control-flow graphs,
see [the bytecode tools and issue evidence recipes](../tools/bytecode/README.md).
The tools run offline on explicitly supplied local artifacts and complement the
source index.

### Tool selection from January 2027 dogfood

Route by the question rather than requiring a graph query for every task.

- Start with source search, SCIP when exact compiler-resolved references matter,
  and detekt/tests for validation. In one 26.2.x trial, ast-grep 0.51.4 found 20
  active Java injection annotations versus 33 textual hits (the latter included
  comments and inactive variants). AST shape is not semantic resolution.
- Use ranked context for cross-file change impact when a few exact seeds suffice.
  In the Registry pilot above, aggregate input fell about 33% for Terra and 28%
  for Luna. A separate TerraBlender regression-plan pilot used a compact
  event-folded CFG: aggregate input fell about 31% for Terra, but increased
  slightly for Luna, which also confused ASM instruction indices with actual
  bytecode offsets. The bytecode tools now expose exact JVM BCI alongside
  existing ASM indices, including retained event-slice anchors. A subsequent
  focused Luna check using two exact transformed methods scored all nine BCI
  observations correctly with and without BCI annotations when `javap` was
  available. Confirm offsets with `javap`; these small, task-specific pilots
  do not establish universal improvement or billing savings.
- ArchUnit 1.5.1 and JDK 25 `jdeps` worked as independent compiled-method/class
  dependency checks, but add no mandatory dependency. Compiled edges omit
  inlined source calls, and static references do not imply runtime dispatch.
- Keep Glean opt-in unless a concrete query needs its richer database.

**Experimental interprocedural/receiver analysis (not dependencies):**
[SootUp](https://soot-oss.github.io/SootUp/) 4.0.0 Jimple and CHA/RTA produced
useful bounded call graphs from actual transformed 26.2 Fabric classes.
Use analysis-only classpath overlays: retain exact transformed classes and
required interfaces, exclude concrete untransformed mixin definitions where
they would pollute dispatch, and record missing libraries.

SootUp's CHA-seeded Spark (`SparkCallGraphConfig`,
`onFlyCallGraph(false)`) distinguished separate allocation and router
`Operation` lambdas in a synthetic fixture where CHA/RTA returned both.
It repeated that distinction on an isolated transformed NoiseChunk candidate
in about two seconds, preserving the constructor/consumption chain. But
Spark also omitted real callback/positional targets when the independent
TerraBlender roots lacked externally supplied receivers. Do not infer the
absence of a runtime call from a missing points-to edge; compare with CHA,
exact bytecode and tests.
[Issue #82](https://github.com/let-value/terrasect/issues/82#issuecomment-8275103582)
and [issue #86](https://github.com/let-value/terrasect/issues/86#issuecomment-8275103959)
record the exact historical recipes and limitations.

WALA 1.9.0 0-CFA and 0-1-CFA also separated the two synthetic lambda targets,
but a bounded real Minecraft attempt reached 40,000 nodes without a complete
result. SootUp/Heros IFDS distinguished a finite explicit marker protocol
in a nested restoration fixture, not general ThreadLocal alias/lifetime
semantics; exception return-site modeling remained incomplete. Spark on-the-fly
and Qilin did not complete the bounded fixture trials (timeout/heap exhaustion).
Keep these tools experimental; they are options to re-evaluate when the
actual task justifies their setup and coverage costs.

---

## 2. detekt quality gate

Wired through the official Gradle plugin (version pinned in
`gradle/libs.versions.toml`, configured in `stonecutter.gradle.kts`):

```sh
./gradlew detekt          # analyze first-party Kotlin sources; fail on new findings
./gradlew detektBaseline  # regenerate the baseline — a team decision, not routine
```

- **Config:** `config/detekt/detekt.yml` — overrides only, applied on top of
  detekt's defaults (`buildUponDefaultConfig = true`). Deactivated rules are
  generic style rules that conflict with the repo's documented direct style
  (MagicNumber, ReturnCount, MatchingDeclarationName, TopLevelPropertyNaming);
  each carries its rationale inline. Wildcard imports are allow-listed to the
  established internal/test idioms via `excludeImports`.
- **Baseline ratchet:** `config/detekt/baseline.xml` freezes pre-existing
  findings (191 entries at onboarding, 2026-12 — dominated by LongMethod,
  LongParameterList, CyclomaticComplexMethod, and e2e package/directory
  mismatches). CI (`.github/workflows/ci.yml`) fails only on findings *outside*
  the baseline, so new code is held to the gate while history doesn't block.
- **Reports:** the task also writes `build/reports/detekt/detekt.[md|html|xml|sarif]`
  including a complexity report — a quick structural-insight view per run.
- **Source scope:** the `detekt { source.setFrom(...) }` block in
  `stonecutter.gradle.kts` lists every first-party Kotlin root. e2e/e2e-compat
  entries must stay at the per-sourceset `kotlin` directories: detekt's
  InvalidPackageDeclaration infers the source root from each input path.

---

## 3. Agent workflow notes

- Before refactoring a shared symbol, check its referencing documents in the
  SCIP index (§1) so call sites move together — the repo's standing convention.
- After Kotlin changes, run `./gradlew detekt` over the touched sources (or the
  full task before committing). New violations must be fixed or consciously
  baselined as a team.
- When a detekt finding looks like repo idiom rather than debt (e.g. a new
  wildcard-import pattern), extend `excludeImports`/config with the rationale
  instead of silencing individual findings.
