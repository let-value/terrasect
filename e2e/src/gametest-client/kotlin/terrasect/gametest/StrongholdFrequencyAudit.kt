//? if latest {
package terrasect.gametest

import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState
import net.minecraft.core.Holder
import net.minecraft.core.registries.Registries
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.chunk.status.ChunkStatus
import net.minecraft.world.level.levelgen.structure.Structure
import net.minecraft.world.level.levelgen.structure.placement.ConcentricRingsStructurePlacement
import org.apache.commons.lang3.function.FailableConsumer
import org.slf4j.LoggerFactory
import terrasect.definition.PresetRegistry
import terrasect.definition.RegionRegistry
import terrasect.extender.StructurePlacementExtender
import terrasect.generation.DimensionContext

private const val DISABLED_PRESET = "__disabled__"
private const val FREQUENCY_PRESET = "stronghold_frequency_audit"
private const val SEED = "structure-constraints"
private const val DIMENSION = "minecraft:overworld"
private val log = LoggerFactory.getLogger("StrongholdFrequencyAudit")

internal fun runStrongholdFrequencyAudit(context: ClientGameTestContext) {
  val previousPreset = PresetRegistry.forcePresetId
  val previousRegistry = PresetRegistry.presets[FREQUENCY_PRESET]
  check(DISABLED_PRESET !in PresetRegistry.presets) { "disabled baseline must have no registered preset" }
  PresetRegistry.presets[FREQUENCY_PRESET] = RegionRegistry().apply {
    setRoot(DIMENSION, "overworld_root")
    region("overworld_root").structures { frequency(0f) }
  }
  try {
    lateinit var control: PositiveStart
    runWorld(context, DISABLED_PRESET) { server -> control = findPositiveStart(server) }
    runWorld(context, FREQUENCY_PRESET) { server -> checkFrequency(server, control) }
  } finally {
    PresetRegistry.forcePresetId = previousPreset
    if (previousRegistry == null) PresetRegistry.presets.remove(FREQUENCY_PRESET)
    else PresetRegistry.presets[FREQUENCY_PRESET] = previousRegistry
  }
}

private fun runWorld(context: ClientGameTestContext, preset: String, probe: (MinecraftServer) -> Unit) {
  PresetRegistry.forcePresetId = preset
  val game = context.worldBuilder().setUseConsistentSettings(false).adjustSettings { settings ->
    settings.seed = SEED
    settings.gameMode = WorldCreationUiState.SelectedGameMode.CREATIVE
  }.create()
  try {
    game.server.runOnServer(FailableConsumer<MinecraftServer, Exception> { server -> probe(server) })
  } finally {
    game.close()
  }
}

private data class PositiveStart(val position: ChunkPos, val seed: Long, val placementSeed: Long)

private fun stronghold(server: MinecraftServer): Holder<Structure> =
  server.registryAccess().lookupOrThrow(Registries.STRUCTURE).listElements()
    .filter { it.unwrapKey().map { key -> key.identifier().toString() == "minecraft:stronghold" }.orElse(false) }
    .findFirst().orElseThrow()

private fun ringPlacement(level: ServerLevel, holder: Holder<Structure>): ConcentricRingsStructurePlacement {
  val placements = level.chunkSource.generatorState.getPlacementsForStructure(holder)
  check(placements.size == 1) { "inconclusive: expected one stronghold placement, observed $placements" }
  val ring = placements.single() as? ConcentricRingsStructurePlacement
  return checkNotNull(ring) { "inconclusive: stronghold placement is not ConcentricRings" }
}

private fun ringFrequency(ring: ConcentricRingsStructurePlacement): Float =
  (ring as StructurePlacementExtender).`terrasect$frequency`()

private fun validStrongholdStart(level: ServerLevel, holder: Holder<Structure>, position: ChunkPos): Boolean {
  val chunk = level.getChunk(position.x, position.z, ChunkStatus.STRUCTURE_STARTS, true)!!
  val start = chunk.getStartForStructure(holder.value())
  if (start?.isValid != true) return false
  check(start.chunkPos == position) { "inconclusive: actual start chunk differs from candidate $position" }
  return true
}

private fun findPositiveStart(server: MinecraftServer): PositiveStart {
  val level = server.overworld()
  check(DimensionContext.get(DIMENSION) == null) { "inconclusive: baseline has an active Terrasect context" }
  val holder = stronghold(server)
  val state = level.chunkSource.generatorState
  val ring = ringPlacement(level, holder)
  check(ringFrequency(ring) == 1f) { "inconclusive: baseline ring placement frequency is not 1" }
  val candidates = checkNotNull(state.getRingPositionsFor(ring)) { "inconclusive: missing baseline ring positions" }
    .sortedBy { it.x.toLong() * it.x + it.z.toLong() * it.z }
    .take(4)
  for (candidate in candidates) {
    val eligible = ring.isStructureChunk(state, candidate.x, candidate.z)
    check(eligible) { "inconclusive: baseline ring candidate $candidate failed placement check" }
    val valid = validStrongholdStart(level, holder, candidate)
    log.info(
      "stronghold frequency baseline: seed={} candidate={} eligible={} valid={}",
      level.seed, candidate, eligible, valid,
    )
    if (valid) return PositiveStart(candidate, level.seed, state.levelSeed)
  }
  error("inconclusive: no valid baseline stronghold among nearest four ring candidates $candidates")
}

private fun checkFrequency(server: MinecraftServer, control: PositiveStart) {
  val level = server.overworld()
  val context = checkNotNull(DimensionContext.get(DIMENSION)) { "inconclusive: frequency preset context absent" }
  val rule = checkNotNull(context.root.structures) { "inconclusive: root structure constraints absent" }
  check(rule.frequency == 0f && rule.spacing == null && rule.separation == null) {
    "inconclusive: expected only frequency 0"
  }
  check(rule.forced.isEmpty() && rule.selection == null) { "inconclusive: force or selection present" }
  val holder = stronghold(server)
  val state = level.chunkSource.generatorState
  check(level.seed == control.seed && state.levelSeed == control.placementSeed) { "inconclusive: world seeds differ" }
  val ring = ringPlacement(level, holder)
  val frequency = ringFrequency(ring)
  val position = control.position
  check(context.traverser.traverse(position.x shl 4, position.z shl 4, context.cache).region === context.root) {
    "inconclusive: control candidate does not resolve to the frequency root"
  }
  val positions = checkNotNull(state.getRingPositionsFor(ring)) { "inconclusive: missing constrained ring positions" }
  check(position in positions) { "inconclusive: baseline candidate $position absent from constrained ring list" }
  val eligible = ring.isStructureChunk(state, position.x, position.z)
  val valid = validStrongholdStart(level, holder, position)
  log.info(
    "stronghold frequency constrained: seed={} candidate={} rootFrequency={} ringFrequency={} eligible={} valid={}",
    level.seed, position, rule.frequency, frequency, eligible, valid,
  )
  if (valid) check(frequency == 1f) { "inconclusive: valid start with unexpected ring frequency $frequency" }
  check(!valid) { "frequency 0 retained a valid stronghold at $position (ring frequency=$frequency)" }
}
//?}
