//? if latest {
package terrasect.gametest

import net.minecraft.core.BlockPos
import net.minecraft.core.Holder
import net.minecraft.core.HolderSet
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.chunk.status.ChunkStatus
import net.minecraft.world.level.levelgen.structure.Structure
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement
import org.slf4j.LoggerFactory
import terrasect.compat.ResourceKeyCompat
import terrasect.extender.ChunkGeneratorStructureStateExtender
import terrasect.extender.StructurePlacementExtender
import terrasect.generation.DimensionContext

private val log = LoggerFactory.getLogger("OrdinarySpacingLocateAudit")

internal fun checkOrdinarySpacingLocate(server: MinecraftServer) {
  val level = server.overworld()
  val state = level.chunkSource.generatorState
  val context =
    checkNotNull((state as ChunkGeneratorStructureStateExtender).`terrasect$getDimensionContext`())
  check(context === DimensionContext.get("minecraft:overworld") && context.forcedStructures == null)
  val set =
    state
      .possibleStructureSets()
      .single {
        it.unwrapKey().orElse(null)?.let(ResourceKeyCompat::getKeyId) == "minecraft:ruined_portals"
      }
      .value()
  val original = set.placement() as RandomSpreadStructurePlacement
  val copied =
    checkNotNull(context.structureLookup)
      .getFilteredSets(checkNotNull(context.root.structures))
      .single { it.value().structures() == set.structures() }
      .value()
      .placement() as RandomSpreadStructurePlacement
  check(original !== copied && original.spacing() == 40 && original.separation() == 15)
  check(
    copied.spacing() == 8 &&
      copied.separation() == 4 &&
      (copied as StructurePlacementExtender).`terrasect$frequency`() == 1f
  )
  val seed = state.levelSeed
  val originalPos = original.getPotentialStructureChunk(seed, 0, 0)
  val copiedPos = copied.getPotentialStructureChunk(seed, originalPos.x, originalPos.z)
  check(!copied.isStructureChunk(state, originalPos.x, originalPos.z))
  val grid =
    (0 until 40 step 8).flatMap { x ->
      (0 until 40 step 8).map { z -> copied.getPotentialStructureChunk(seed, x, z) }
    }
  val witness =
    checkNotNull(
      grid.firstNotNullOfOrNull { pos ->
        val chunk = level.getChunk(pos.x, pos.z, ChunkStatus.STRUCTURE_STARTS, true)!!
        set.structures().firstNotNullOfOrNull { entry ->
          val holder = entry.structure()
          val start = chunk.getStartForStructure(holder.value())
          if (start?.isValid == true && start.chunkPos == pos) pos to holder else null
        }
      }
    ) {
      "inconclusive: no valid ordinary portal in ${grid.size} candidates"
    }
  val (pos, holder) = witness
  check(pos != originalPos && copied.isStructureChunk(state, pos.x, pos.z))
  check(!original.isStructureChunk(state, pos.x, pos.z))
  check(state.getPlacementsForStructure(holder).single() === original)
  log.info(
    "ordinary locate: seed=$seed original=$originalPos copyAtOriginal=$copiedPos " +
      "generated=$pos holder=${holder.unwrapKey()} candidates=${grid.size}"
  )
  checkLocate(level, witness, grid, copied, originalPos)
}

private fun checkLocate(
  level: ServerLevel,
  witness: Pair<ChunkPos, Holder<Structure>>,
  grid: List<ChunkPos>,
  copied: RandomSpreadStructurePlacement,
  originalPos: ChunkPos,
) {
  val (pos, holder) = witness
  val originalChunk =
    level.getChunk(originalPos.x, originalPos.z, ChunkStatus.STRUCTURE_STARTS, true)!!
  check(originalChunk.getStartForStructure(holder.value())?.isValid != true) {
    "inconclusive: original grid also has a valid start for the witness holder"
  }
  val found =
    level.chunkSource.generator.findNearestMapStructure(
      level,
      HolderSet.direct(listOf(holder)),
      BlockPos(pos.middleBlockX, 64, pos.middleBlockZ),
      0,
      false,
    )
  log.info("ordinary locate: generated={} holder={} found={}", pos, holder.unwrapKey(), found)
  check(found != null && found.second == holder) {
    "ordinary locate missed a generated off-grid start in the examined placement cell"
  }
  val located =
    checkNotNull(grid.firstOrNull { copied.getLocatePos(it) == found.first }) {
      "locate returned outside the effective grid in the examined cell"
    }
  val chunk = level.getChunk(located.x, located.z, ChunkStatus.STRUCTURE_STARTS, true)!!
  val start = chunk.getStartForStructure(holder.value())
  check(start?.isValid == true && start.chunkPos == located)
}
//?}
