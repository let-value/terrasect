//? if latest {
package terrasect.gametest

import kotlin.math.ceil
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState
import net.minecraft.core.BlockPos
import net.minecraft.core.HolderSet
import net.minecraft.server.MinecraftServer
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.chunk.status.ChunkStatus
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement
import org.apache.commons.lang3.function.FailableConsumer
import org.slf4j.LoggerFactory
import terrasect.definition.PresetRegistry
import terrasect.definition.RegionRegistry
import terrasect.generation.DimensionContext
import terrasect.generation.ForcedSite
import terrasect.handler.StructureHandler
import terrasect.lookup.ForcedStructureStart

private const val OFF = "forced_anchor_audit_off"
private const val ON = "forced_anchor_audit_on"
private const val DIMENSION = "minecraft:overworld"
private const val VILLAGE = "minecraft:village_plains"
private val log = LoggerFactory.getLogger("ForcedAnchorAudit")

private data class AnchorControl(
  val site: ForcedSite,
  val address: List<Byte>,
  val center: Pair<Int, Int>,
  val seed: Long,
)

internal fun runForcedAnchorAudit(
  context: ClientGameTestContext,
  seed: String,
  target: String,
  preset: (Boolean) -> RegionRegistry,
) {
  val previousPreset = PresetRegistry.forcePresetId
  val previousRegistries = listOf(OFF, ON).associateWith { PresetRegistry.presets[it] }
  try {
    for ((id, anchor) in listOf(OFF to false, ON to true)) {
      PresetRegistry.presets[id] = preset(anchor).apply {
        region(checkNotNull(getRoot(DIMENSION))).structures { blockNames(VILLAGE) }
        region(target).structures { force(VILLAGE) }
      }
    }
    lateinit var control: AnchorControl
    runWorld(context, OFF, seed) { server -> control = baseline(server, target) }
    runWorld(context, ON, seed) { server -> anchored(server, target, control) }
  } finally {
    PresetRegistry.forcePresetId = previousPreset
    previousRegistries.forEach { (id, previous) ->
      if (previous == null) PresetRegistry.presets.remove(id)
      else PresetRegistry.presets[id] = previous
    }
  }
}

private fun runWorld(
  context: ClientGameTestContext,
  presetId: String,
  seed: String,
  probe: (MinecraftServer) -> Unit,
) {
  PresetRegistry.forcePresetId = presetId
  val game = context.worldBuilder().setUseConsistentSettings(false).adjustSettings { settings ->
    settings.seed = seed
    settings.gameMode = WorldCreationUiState.SelectedGameMode.CREATIVE
  }.create()
  try {
    game.server.runOnServer(FailableConsumer<MinecraftServer, Exception> { server -> probe(server) })
  } finally {
    game.close()
  }
}

private fun address(ctx: DimensionContext, target: String, x: Int, z: Int): List<Byte>? {
  val step = ctx.traverser.traverse(x, z, ctx.cache)
  if (step.region.name != target) return null
  return List(step.id.position()) { step.id.get(it) }
}

private fun planAt(ctx: DimensionContext, x: Int, z: Int): ForcedStructureStart {
  val rules = ctx.traverser.traverse(x, z, ctx.cache).region.structures
  check(rules?.selection?.evaluate(VILLAGE, null) == false) { "inconclusive: random village not blocked" }
  val forced = checkNotNull(ctx.forcedStructures) { "inconclusive: missing forced planner" }
  val sites = forced.sitesAt(ctx.traverser, ctx.cache, x, z)
  check(sites.size == 1 && sites.single().entry.id == VILLAGE) { "inconclusive: expected one forced village" }
  return sites.single()
}

private fun validStart(
  server: MinecraftServer,
  plan: ForcedStructureStart,
  position: ChunkPos,
  locate: Boolean = false,
): Boolean {
  val level = server.overworld()
  val chunk = level.getChunk(position.x, position.z, ChunkStatus.STRUCTURE_STARTS, true)!!
  val holder = plan.entry.holder
  val start = chunk.getStartForStructure(holder.value())
  if (start?.isValid != true || start.chunkPos != position) return false
  if (locate) {
    val state = level.chunkSource.generatorState
    val placements = state.getPlacementsForStructure(holder)
    val spread = placements.filterIsInstance<RandomSpreadStructurePlacement>()
    check(spread.isNotEmpty() && spread.size == placements.size) {
      "inconclusive: random spread fixture required"
    }
    val potential = spread.map {
      it.getPotentialStructureChunk(state.levelSeed, position.x, position.z)
    }
    check(position !in potential) { "inconclusive: forced site overlaps ordinary grid" }
    check(StructureHandler.resolveLocateSet(setOf(holder), level, position.x, position.z) == null) {
      "inconclusive: ordinary selection must filter the forced holder at its site"
    }
    check(
      potential.all { StructureHandler.resolveLocateSet(setOf(holder), level, it.x, it.z) == null }
    ) {
      "inconclusive: ordinary selection must filter every grid potential"
    }
    val generator = level.chunkSource.generator
    val structures = HolderSet.direct(listOf(holder))
    val origin = BlockPos(plan.site.blockX, 64, plan.site.blockZ)
    val references = start.references
    val found = generator.findNearestMapStructure(level, structures, origin, 0, false)
    check(
      found != null &&
        found.second == holder &&
        spread.any { it.getLocatePos(position) == found.first }
    ) {
      "vanilla locate missed an off-grid forced start in the same placement cell"
    }
    val skipKnown = generator.findNearestMapStructure(level, structures, origin, 0, true)
    log.info(
      "forced locate: site={} ordinary={} found={} skipKnown={} refs={} -> {}",
      position,
      potential,
      found,
      skipKnown,
      references,
      start.references,
    )
    check(skipKnown == null) { "reference-counting locate must retain ordinary behavior" }
    check(start.references == references) { "forced locate must not add structure references" }
  }
  return true
}

private fun baseline(server: MinecraftServer, target: String): AnchorControl {
  val ctx = checkNotNull(DimensionContext.get(DIMENSION)) { "inconclusive: missing OFF context" }
  check(ctx.traverser.offsetX == 0 && ctx.traverser.offsetZ == 0) { "inconclusive: OFF already anchored" }
  val center = checkNotNull(ctx.locator.query(".$target")) { "inconclusive: target not locatable" }
  val id = checkNotNull(address(ctx, target, center.centerX, center.centerZ)) {
    "inconclusive: target center is outside its region"
  }
  val plan = planAt(ctx, center.centerX, center.centerZ)
  val site = plan.site
  val position = ChunkPos(site.chunkX, site.chunkZ)
  val sameOwner = address(ctx, target, position.middleBlockX, position.middleBlockZ) == id
  val decision = ctx.forcedStructures!!.query(ctx.traverser, ctx.cache, position.x, position.z)
  val valid = validStart(server, plan, position)
  log.info(
    "forced anchor OFF: address={} center=({}, {}) site=({}, {}) chunk={} " +
      "radius={} owner={} starts={} banned={} valid={}",
    id, center.centerX, center.centerZ, site.blockX, site.blockZ, position, site.radius,
    sameOwner, decision.starts.map { it.entry.id }, decision.banned, valid,
  )
  check(sameOwner && decision.starts.any { sameSite(it, plan) } && decision.banned && valid) {
    "inconclusive: OFF did not provide a valid owned forced-site control"
  }
  return AnchorControl(site, id, center.centerX to center.centerZ, server.overworld().seed)
}

private fun anchored(server: MinecraftServer, target: String, control: AnchorControl) {
  val ctx = checkNotNull(DimensionContext.get(DIMENSION)) { "inconclusive: missing ON context" }
  val ox = ctx.traverser.offsetX
  val oz = ctx.traverser.offsetZ
  val center = checkNotNull(ctx.locator.query(".$target")) { "inconclusive: anchored target not locatable" }
  val id = address(ctx, target, center.centerX, center.centerZ)
  val x = control.site.blockX - ox
  val z = control.site.blockZ - oz
  val expected = ChunkPos(x shr 4, z shr 4)
  val raw = ChunkPos(control.site.chunkX, control.site.chunkZ)
  val nonaligned = ox % 16 != 0 || oz % 16 != 0
  log.info(
    "forced anchor ON: address={} center=({}, {}) offset=({}, {}) expected=({}, {}) chunk={} rawChunk={} " +
      "nonaligned={}",
    id, center.centerX, center.centerZ, ox, oz, x, z, expected, raw, nonaligned,
  )
  check(server.overworld().seed == control.seed && id == control.address) { "inconclusive: seed/address changed" }
  check((center.centerX to center.centerZ) == (control.center.first - ox to control.center.second - oz)) {
    "inconclusive: locator did not map the same instance"
  }
  check(
    nonaligned && expected != raw &&
      address(ctx, target, expected.middleBlockX, expected.middleBlockZ) == id,
  ) {
    "inconclusive: translated start chunk does not distinguish owned target translation"
  }
  val plan = planAt(ctx, center.centerX, center.centerZ)
  val forced = checkNotNull(ctx.forcedStructures)
  val decision = forced.query(ctx.traverser, ctx.cache, expected.x, expected.z)
  val rawDecision = forced.query(ctx.traverser, ctx.cache, raw.x, raw.z)
  val valid = validStart(server, plan, expected, locate = true)
  val start = decision.starts.any { sameSite(it, plan) }
  log.info(
    "forced anchor observed: plannerSite=({}, {}) radius={} expectedStarts={} expectedBanned={} " +
      "expectedValid={} rawStarts={} rawBanned={}",
    plan.site.blockX, plan.site.blockZ, plan.site.radius, decision.starts.map { it.entry.id }, decision.banned,
    valid, rawDecision.starts.map { it.entry.id }, rawDecision.banned,
  )
  val banMatches = checkBanWitness(ctx, target, control, x, z)
  check((plan.site.blockX to plan.site.blockZ) == (x to z)) { "planner site did not translate to ($x, $z)" }
  check(plan.site.index == control.site.index && plan.site.radius == control.site.radius) {
    "anchor changed forced site identity or radius"
  }
  check(start && decision.banned && valid) { "anchored forced start missing at translated world chunk $expected" }
  check(rawDecision.starts.none { sameSite(it, plan) }) {
    "anchored plan still indexed the same site at raw generator chunk $raw"
  }
  check(banMatches != false) { "anchored forced-site radius uses the wrong coordinate space" }
  check(banMatches != null) { "inconclusive: no same-instance discriminatory ban witness" }
}

private fun sameSite(a: ForcedStructureStart, b: ForcedStructureStart): Boolean =
  a.entry.holder == b.entry.holder && a.site.index == b.site.index &&
    a.site.blockX == b.site.blockX && a.site.blockZ == b.site.blockZ && a.site.radius == b.site.radius

private fun touches(position: ChunkPos, x: Int, z: Int, radius: Float): Boolean {
  val minX = position.x shl 4
  val minZ = position.z shl 4
  val dx = x.toDouble() - x.coerceIn(minX, minX + 15)
  val dz = z.toDouble() - z.coerceIn(minZ, minZ + 15)
  return dx * dx + dz * dz <= radius.toDouble() * radius
}

private fun checkBanWitness(
  ctx: DimensionContext,
  target: String,
  control: AnchorControl,
  x: Int,
  z: Int,
): Boolean? {
  val site = control.site
  val reach = ceil(site.radius / 16).toInt()
  val cx = x shr 4
  val cz = z shr 4
  val candidates = listOf(
    ChunkPos(cx + reach, cz), ChunkPos(cx - reach, cz),
    ChunkPos(cx, cz + reach), ChunkPos(cx, cz - reach),
    ChunkPos(cx, cz), ChunkPos(site.chunkX, site.chunkZ),
  )
  val witness = candidates.firstOrNull { position ->
    address(ctx, target, position.middleBlockX, position.middleBlockZ) == control.address &&
      touches(position, x, z, site.radius) != touches(position, site.blockX, site.blockZ, site.radius)
  } ?: return null
  val translated = touches(witness, x, z, site.radius)
  val raw = touches(witness, site.blockX, site.blockZ, site.radius)
  val actual = ctx.forcedStructures!!.query(ctx.traverser, ctx.cache, witness.x, witness.z).banned
  log.info("forced anchor ban witness: chunk={} translated={} raw={} actual={}", witness, translated, raw, actual)
  return translated == actual
}
//?}
