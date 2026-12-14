# Code Intelligence & Quality Tooling

Structural insight and quality gates for Terrasect. Two layers are onboarded; a
third (structural search/rewrite) is deferred until a review surfaces a need it
alone can fill.

| Layer | Question | Tool |
|---|---|---|
| Semantic index | Where is X defined; which files reference it | [SCIP](https://scip-code.org) via `scip-java` + `scip` CLI |
| Quality analysis | What's wrong; what to refactor; CI gate | [detekt](https://detekt.dev) via the Gradle plugin, baseline-ratcheted |
| Structural query/rewrite | Find/rewrite code by AST shape | *deferred* — `ast-grep` is installed on dev machines but not integrated |

A SCIP index is navigation, not judgment: it never says a method is too complex.
detekt is judgment without resolution: it can't answer "who calls this". Use
both — the index to scope a refactor, detekt to measure it.

---

## 1. SCIP semantic index

`tools/scip/index.sh` builds `index.scip` (repo root, git-ignored) for the
active development version:

```sh
tools/scip/index.sh              # defaults to :common:<active>:clean :common:<active>:testClasses
tools/scip/index.sh <tasks...>   # custom Gradle task list
```

How it works: `scip-java index` injects a Gradle init script that attaches a
SCIP javac plugin and dumps a source/classpath config after each Kotlin compile
task; the configs are then indexed in-process with the Kotlin Analysis API. The
init script hooks `allprojects`, so Stonecutter's version-qualified projects are
covered — the wrapper scopes the run to `:common:<active>` (active version is
read from `stonecutter.gradle.kts`) to keep it bounded. Expect a few minutes;
the `clean` first is required because up-to-date compile tasks emit no index
shards. `buildSrc` gets indexed as a side effect (including generated DSL
accessors — filter those out at query time by `relative_path`).

### Querying

The `scip` CLI (v0.10.0+) reads the index directly:

```sh
scip stats index.scip        # documents/symbols/occurrences overview
scip lint index.scip         # index sanity; "no matching SymbolInformation"
                             # errors for external (Minecraft/Gradle API) symbols
                             # are expected noise — filter with grep -v
```

For SQL over the index, convert to SQLite:

```sh
scip expt-convert index.scip --output index.db   # git-ignored
sqlite3 index.db
```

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

Caveat: `scip-java` does not populate occurrence roles, so the `mentions.role`
column can't separate definitions from references. Treat mentions in documents
*other than* the defining file as references. For exact positions, use the JSON
dump (`occurrences[].TypedRange` carries line/character ranges):

```sh
scip print --json index.scip | jq -r '
  .documents[] as $d | $d.occurrences[]?
  | select(.symbol | contains("cache/RegionsCache#"))
  | "\($d.relative_path):\(.TypedRange.SingleLineRange.line // .TypedRange.MultiLineRange.startLine // "?")"'
```

The index is a snapshot: rebuild with `tools/scip/index.sh` after large
refactors or when queries return stale results. It covers the active version's
sources; other matrix versions share those sources via Stonecutter, so the
index is representative for navigation.

### Installing the SCIP tools (new machine)

```sh
# scip-java (JVM CLI; uses the repo's own Gradle cache at index time)
cs bootstrap --assembly -o ~/.local/bin/scip-java \
  org.scip-code:scip-java:<latest> --main org.scip_code.scip_java.ScipJava
# latest: https://repo1.maven.org/maven2/org/scip-code/scip-java/

# scip CLI (query side)
# https://github.com/scip-code/scip/releases — pick the platform tarball,
# verify its .sha256, install to ~/.local/bin (check it is on PATH)
```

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