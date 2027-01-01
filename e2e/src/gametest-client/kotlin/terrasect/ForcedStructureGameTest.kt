//? if latest {
package terrasect.gametest

import java.nio.file.Path
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext
import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState
import net.minecraft.core.BlockPos
import net.minecraft.core.Holder
import net.minecraft.core.HolderSet
import net.minecraft.core.registries.Registries
import net.minecraft.server.MinecraftServer
import net.minecraft.world.level.chunk.status.ChunkStatus
import net.minecraft.world.level.levelgen.structure.Structure
import org.apache.commons.lang3.function.FailableConsumer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.slf4j.LoggerFactory
import terrasect.cache.RegionsCache
import terrasect.definition.PresetRegistry
import terrasect.definition.RegionRegistry
import terrasect.definition.Strategy
import terrasect.generation.DimensionContext
import terrasect.generation.ForcedSite
import terrasect.generation.Traverser
import terrasect.lookup.CompiledForcedStructures
import terrasect.lookup.ForcedStructureStart

private val log = LoggerFactory.getLogger("ForcedStructureGameTest")

private const val SEED = "forced-structures"
private const val FORCED_PRESET = "forced_structure_village"
private const val DENSE_PRESET = "forced_structure_village_dense"
private const val FORCED_ID = "minecraft:village_plains"
private const val DENSE_FILLER_ID = "minecraft:ruined_portal"
private const val OUTSIDE_RING_CHUNKS = 3
private const val CAMERA_YAW = 0f
private const val CAMERA_PITCH = 90f

private val SCREENSHOTS_BASE: Path by lazy { e2eScreenshotsBase(object {}.javaClass) }

private fun configureAerialCamera(client: Minecraft) {
  client.player?.let { player ->
    player.xRot = CAMERA_PITCH
    player.yRot = CAMERA_YAW
    player.abilities.mayfly = true
    player.abilities.flying = true
    player.onUpdateAbilities()
  }
}

private fun registerPresets() {
  PresetRegistry.presets[FORCED_PRESET] =
    RegionRegistry().apply {
      setRoot("minecraft:overworld", "overworld_root")
      region("overworld_root").structures { force(FORCED_ID) }
    }
  PresetRegistry.presets[DENSE_PRESET] =
    RegionRegistry().apply {
      setRoot("minecraft:overworld", "overworld_root")
      region("overworld_root").structures {
        force(FORCED_ID)
        // Density maxed but restricted to ruined portals: they can start broadly enough that this
        // proves the random pass still runs outside the forced ban radius without relying on the
        // forced site's biome. Without the restriction every set generates in every chunk, which
        // hangs world generation.
        allowNames(DENSE_FILLER_ID)
        spacing(1)
        separation(0)
        frequency(1f)
      }
    }
}

private data class CandidateKey(
  val holder: Holder<Structure>,
  val index: Int,
  val x: Int,
  val z: Int,
  val radius: Float,
)

private fun candidateKey(start: ForcedStructureStart) = CandidateKey(
  start.entry.holder, start.site.index, start.site.blockX, start.site.blockZ, start.site.radius,
)

private fun firstPlanned(
  forced: CompiledForcedStructures,
  traverser: Traverser,
  cache: RegionsCache,
  requested: Set<Holder<Structure>>,
  bounds: Pair<IntRange, IntRange>,
): Pair<Int, CandidateKey?> {
  var queries = 0
  for (cx in bounds.first) for (cz in bounds.second) {
    queries++
    val start = forced.query(traverser, cache, cx, cz).starts.firstOrNull { it.entry.holder in requested }
    if (start != null) return queries to candidateKey(start)
  }
  return queries to null
}

internal fun checkDetachedRootCandidates(server: MinecraftServer) {
  val registry = RegionRegistry()
  registry.region("bounded_detached_root").structures { force(FORCED_ID) }
  val traverser = Traverser(server.overworld().seed, registry.buildTree("bounded_detached_root"))
  val cache = RegionsCache(200)
  val forced = checkNotNull(CompiledForcedStructures.build(traverser.seed, traverser.root, server.registryAccess()))
  val known = forced.sitesAt(traverser, cache, 0, 0).single()
  checkBoundedCandidates(server, forced, traverser, cache, known)
  checkTwoBudgetCandidates(server)
}

private fun checkTwoBudgetCandidates(server: MinecraftServer) {
  val registry = RegionRegistry()
  registry.region("root").strategy(Strategy.hex().tiling())
  registry.region("tile").parent("root").radius(256).structures {
    forceRadius(FORCED_ID, 32)
    forceRadius(DENSE_FILLER_ID, 24)
  }
  val traverser = Traverser(server.overworld().seed, registry.buildTree("root"))
  val cache = RegionsCache(200)
  val forced = checkNotNull(CompiledForcedStructures.build(traverser.seed, traverser.root, server.registryAccess()))
  val planned = forced.sitesAt(traverser, cache, 8, 8)
  check(planned.size == 2)
  val xs = planned.minOf { it.site.chunkX }..planned.maxOf { it.site.chunkX }
  val zs = planned.minOf { it.site.chunkZ }..planned.maxOf { it.site.chunkZ }
  val both = planned.map { it.entry.holder }.toSet()
  for (requested in listOf(setOf(planned.first().entry.holder), both)) {
    val expected = buildSet {
      for (cx in xs) for (cz in zs) {
        forced.query(traverser, cache, cx, cz).starts.filter { it.entry.holder in requested }
          .forEach { add(candidateKey(it)) }
      }
    }
    check(planned.filter { it.entry.holder in requested }.all { candidateKey(it) in expected })
    check(forced.findCandidates(traverser, cache, requested, xs, zs).map(::candidateKey).toSet() == expected)
    check(forced.findCandidatesLiteral(traverser, cache, requested, xs, zs).map(::candidateKey).toSet() == expected)
    log.info("bounded two-budget oracle: requested={} starts={}", requested.size, expected.size)
  }
}

internal fun checkBoundedCandidates(
  server: MinecraftServer,
  forced: CompiledForcedStructures,
  traverser: Traverser,
  cache: RegionsCache,
  known: ForcedStructureStart,
) {
  val site = known.site
  val wanted = setOf(known.entry.holder)
  val other = server.registryAccess().lookupOrThrow(Registries.STRUCTURE).listElements()
    .filter { it.key().identifier().toString() == "minecraft:stronghold" }.findFirst().orElseThrow()
  fun fresh() = checkNotNull(CompiledForcedStructures.build(traverser.seed, traverser.root, server.registryAccess()))

  fun compare(
    xs: IntRange, zs: IntRange, requested: Set<Holder<Structure>>, cold: Boolean = false,
  ): Set<CandidateKey> {
    fun planner() = if (cold) fresh() else forced
    fun runCache() = if (cold) RegionsCache(200) else cache
    val oracle = planner()
    val candidate = planner()
    val literal = planner()
    val early = planner()
    val oracleCache = runCache()
    val candidateCache = runCache()
    val literalCache = runCache()
    val earlyCache = runCache()
    val before = System.nanoTime()
    val expected = buildSet {
      for (cx in xs) for (cz in zs) {
        oracle.query(traverser, oracleCache, cx, cz).starts
          .filter { it.entry.holder in requested }.forEach { add(candidateKey(it)) }
      }
    }
    val oracleNanos = System.nanoTime() - before
    val started = System.nanoTime()
    val actual = candidate.findCandidates(traverser, candidateCache, requested, xs, zs).map(::candidateKey)
    val candidateNanos = System.nanoTime() - started
    val literalStarted = System.nanoTime()
    val simple = literal.findCandidatesLiteral(traverser, literalCache, requested, xs, zs).map(::candidateKey)
    val literalNanos = System.nanoTime() - literalStarted
    val earlyStarted = System.nanoTime()
    val (queries, first) = firstPlanned(early, traverser, earlyCache, requested, xs to zs)
    val earlyNanos = System.nanoTime() - earlyStarted
    log.info(
      "bounded forced oracle: root={} x={} z={} cells={} requested={} cold={} starts={} " +
        "oracleNs={} candidateNs={} literalNs={} firstPlannedQueries={} firstPlannedNs={}",
      traverser.root.name, xs, zs, xs.count() * zs.count(), requested.size, cold, expected.size,
      oracleNanos, candidateNanos, literalNanos, queries, earlyNanos,
    )
    check(expected == actual.toSet() && actual.size == expected.size) { "bounded candidate parity failed" }
    check(expected == simple.toSet() && simple.size == expected.size) { "literal candidate parity failed" }
    check(if (expected.isEmpty()) first == null else first != null && first in expected)
    return expected
  }

  val xs = site.chunkX - 2..site.chunkX
  val zs = site.chunkZ - 2..site.chunkZ
  check(candidateKey(known) in compare(xs, zs, wanted)) { "bounded inclusive range misses a genuine forced site" }
  check(candidateKey(known) !in compare(site.chunkX - 3 until site.chunkX, zs, wanted))
  val cellX = Math.floorDiv(site.chunkX, 32) * 32
  val cellZ = Math.floorDiv(site.chunkZ, 32) * 32
  val cellXs = cellX until cellX + 32
  val cellZs = cellZ until cellZ + 32
  check(candidateKey(known) in compare(cellXs, cellZs, wanted, cold = true))
  check(candidateKey(known) in compare(cellXs, cellZs, wanted))
  check(compare(cellXs, cellZs, setOf(other)).isEmpty())
  compare(-3..-1, -3..-1, wanted)
}

// Forces a plains village on the overworld root region and verifies, at STRUCTURE_STARTS
// resolution (no full generation needed), that:
//  1. the deterministic forced site's origin chunk holds a StructureStart for exactly that
//     structure, and
//  2. every other chunk touching the site's collision radius holds no structure start at all
//     (the collision ban suppressed the random pass).
// A second world maxes random density (ruined portals at spacing 1 / separation 0 / frequency 1,
// i.e. a placement attempt in every chunk) and re-checks the ban zone stays clean while the
// configured filler remains locatable outside it.
@Suppress("UnstableApiUsage")
object ForcedStructureGameTest : FabricClientGameTest {
  override fun runTest(context: ClientGameTestContext) {
    if (!GameTestFilter.shouldRun(this::class)) return
    registerPresets()
    try {
      runScenario(context, FORCED_PRESET, expectDenseOutside = false, "forced_village")
      runScenario(context, DENSE_PRESET, expectDenseOutside = true, "forced_village_dense")
    } finally {
      PresetRegistry.forcePresetId = null
      PresetRegistry.presets.remove(FORCED_PRESET)
      PresetRegistry.presets.remove(DENSE_PRESET)
    }
  }

  private fun runScenario(
    context: ClientGameTestContext,
    presetId: String,
    expectDenseOutside: Boolean,
    screenshotLabel: String,
  ) {
    PresetRegistry.forcePresetId = presetId
    val game =
      context
        .worldBuilder()
        .setUseConsistentSettings(false)
        .adjustSettings { settings ->
          settings.seed = SEED
          settings.gameMode = WorldCreationUiState.SelectedGameMode.CREATIVE
        }
        .create()
    try {
      var siteX = 0
      var siteZ = 0
      var siteRadius = 0f
      game.server.runOnServer(
        FailableConsumer<MinecraftServer, Exception> { server ->
          val site = runAssertions(server, presetId, expectDenseOutside)
          siteX = site.blockX
          siteZ = site.blockZ
          siteRadius = site.radius
        }
      )
      game.server.runOnServer(
        FailableConsumer<MinecraftServer, Exception> { server ->
          server.commands.performPrefixedCommand(
            server.createCommandSourceStack().withSuppressedOutput(),
            "time set noon",
          )
        }
      )
      // Three aerial shots along +X: the forced site itself, halfway to the ban border, and the
      // border itself, so the transition from forced structure to suppressed zone is visible.
      captureAerial(context, game, siteX, siteZ, "${screenshotLabel}_site")
      captureAerial(
        context,
        game,
        siteX + (siteRadius / 2).toInt(),
        siteZ,
        "${screenshotLabel}_midway",
      )
      captureAerial(context, game, siteX + siteRadius.toInt(), siteZ, "${screenshotLabel}_ban_edge")
    } finally {
      game.close()
    }
  }

  private fun captureAerial(
    context: ClientGameTestContext,
    game: TestSingleplayerContext,
    blockX: Int,
    blockZ: Int,
    label: String,
  ) {
    game.server.runOnServer(
      FailableConsumer<MinecraftServer, Exception> { server ->
        server.playerList.players[0].teleportTo(blockX + 0.5, 100.0, blockZ + 0.5)
      }
    )
    context.waitTicks(10)
    context.runOnClient(
      FailableConsumer<Minecraft, Exception> { client -> configureAerialCamera(client) }
    )
    context.waitTicks(5)
    game.clientLevel.waitForChunksDownload()
    game.clientLevel.waitForChunksRender()
    context.runOnClient(
      FailableConsumer<Minecraft, Exception> { client -> configureAerialCamera(client) }
    )
    context.waitTicks(5)
    val screenshotDir = SCREENSHOTS_BASE.resolve("ForcedStructureTest")
    context.takeScreenshot(TestScreenshotOptions.of(label).withDestinationDir(screenshotDir))
    log.info("screenshot -> {}/{}.png", screenshotDir, label)
  }

  private fun runAssertions(
    server: MinecraftServer,
    presetId: String,
    expectDenseOutside: Boolean,
  ): ForcedSite {
    val level = server.overworld()
    val ctx = DimensionContext.get("minecraft:overworld")
    assertNotNull(ctx, "[$presetId] DimensionContext must be active for the forced preset")
    val forced = ctx!!.forcedStructures
    assertNotNull(
      forced,
      "[$presetId] forced structure lookup must be compiled for the forced preset",
    )

    val sites = forced!!.sitesAt(ctx.traverser, ctx.cache, 0, 0)
    assertEquals(1, sites.size, "[$presetId] root region must plan exactly one forced site")
    val start = sites.single()
    val site = start.site
    log.info(
      "[{}] forced site for {} at block ({},{}) chunk ({},{}) radius={} budget={}",
      presetId,
      start.entry.id,
      site.blockX,
      site.blockZ,
      site.chunkX,
      site.chunkZ,
      site.radius,
      start.entry.budget,
    )

    val structureRegistry = server.registryAccess().lookupOrThrow(Registries.STRUCTURE)
    val structure =
      structureRegistry
        .listElements()
        .filter { h ->
          h.unwrapKey().map { it.identifier().toString() == FORCED_ID }.orElse(false)
        }
        .findFirst()
        .orElseThrow()
        .value()

    val originChunk = level.getChunk(site.chunkX, site.chunkZ, ChunkStatus.STRUCTURE_STARTS, true)!!
    val forcedStart = originChunk.getStartForStructure(structure)
    assertNotNull(
      forcedStart,
      "[$presetId] forced site chunk (${site.chunkX},${site.chunkZ}) must hold a " +
        "$FORCED_ID StructureStart",
    )
    assertTrue(forcedStart!!.isValid, "[$presetId] forced StructureStart must be valid")
    if (!expectDenseOutside) checkBoundedCandidates(server, forced, ctx.traverser, ctx.cache, start)

    val extraStarts = mutableListOf<String>()
    val radiusSq = site.radius.toDouble() * site.radius.toDouble()
    val reachChunks = (site.radius.toInt() shr 4) + 1 + OUTSIDE_RING_CHUNKS
    log.info(
      "[{}] scanning {}x{} chunks around the forced site",
      presetId,
      2 * reachChunks + 1,
      2 * reachChunks + 1,
    )
    for (dz in -reachChunks..reachChunks) {
      for (dx in -reachChunks..reachChunks) {
        val chunkX = site.chunkX + dx
        val chunkZ = site.chunkZ + dz
        val nearestX = site.blockX.coerceIn(chunkX shl 4, (chunkX shl 4) + 15) - site.blockX
        val nearestZ = site.blockZ.coerceIn(chunkZ shl 4, (chunkZ shl 4) + 15) - site.blockZ
        val banned = nearestX.toDouble() * nearestX + nearestZ.toDouble() * nearestZ <= radiusSq
        if (!banned && !expectDenseOutside) continue
        val chunk = level.getChunk(chunkX, chunkZ, ChunkStatus.STRUCTURE_STARTS, true)!!
        for ((other, otherStart) in chunk.getAllStarts()) {
          if (!otherStart.isValid) continue
          if (chunkX == site.chunkX && chunkZ == site.chunkZ && other === structure) continue
          if (banned) {
            extraStarts.add("${other.javaClass.simpleName}@($chunkX,$chunkZ)")
          }
        }
      }
    }
    assertTrue(
      extraStarts.isEmpty(),
      "[$presetId] collision ban must suppress all random structure starts around the forced " +
        "site, found: " +
        extraStarts.joinToString(),
    )
    if (expectDenseOutside) {
      val fillerHolders =
        structureRegistry
          .listElements()
          .filter { h ->
            h.unwrapKey().map { it.identifier().toString() == DENSE_FILLER_ID }.orElse(false)
          }
          .toList()
      assertTrue(fillerHolders.isNotEmpty(), "[$presetId] $DENSE_FILLER_ID must exist")
      val found =
        level.chunkSource.generator.findNearestMapStructure(
          level,
          HolderSet.direct(fillerHolders),
          BlockPos(site.blockX, 64, site.blockZ),
          reachChunks + OUTSIDE_RING_CHUNKS,
          true,
        )
      assertNotNull(
        found,
        "[$presetId] maxed density must locate a $DENSE_FILLER_ID outside the forced ban radius",
      )
      val foundPos = found!!.first
      val foundDx = foundPos.x.toLong() - site.blockX
      val foundDz = foundPos.z.toLong() - site.blockZ
      val foundDistanceSq = foundDx * foundDx + foundDz * foundDz
      log.info(
        "[{}] nearest dense filler {} at block ({},{}) distanceSq={} radiusSq={}",
        presetId,
        DENSE_FILLER_ID,
        foundPos.x,
        foundPos.z,
        foundDistanceSq,
        radiusSq,
      )
      assertTrue(
        foundDistanceSq > radiusSq,
        "[$presetId] nearest $DENSE_FILLER_ID must be outside the forced ban radius",
      )
    }
    log.info(
      "[{}] forced start confirmed at ({},{}), no random starts in ban radius",
      presetId,
      site.chunkX,
      site.chunkZ,
    )
    return site
  }
}
//?}
