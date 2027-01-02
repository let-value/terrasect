//? if latest {
package terrasect.gametest

import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext
import net.minecraft.core.BlockPos
import net.minecraft.core.Holder
import net.minecraft.core.registries.Registries
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.util.RandomSource
import net.minecraft.world.entity.EntityTypes
import net.minecraft.world.entity.MobCategory
import net.minecraft.world.entity.SpawnPlacements
import net.minecraft.world.entity.animal.equine.Horse
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.NaturalSpawner
import net.minecraft.world.level.biome.Biome
import net.minecraft.world.level.biome.Biomes
import net.minecraft.world.level.biome.MobSpawnSettings
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.AABB
import org.apache.commons.lang3.function.FailableConsumer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.slf4j.LoggerFactory
import terrasect.extender.ChunkAccessExtender
import terrasect.generation.DimensionContext

private val log = LoggerFactory.getLogger("WideMobAudit")

@Suppress("UnstableApiUsage")
internal object WideMobAudit {
  private data class Probe(
    val chunk: ChunkPos,
    val drawX: Int,
    val finalX: Int,
    val allowed: Boolean,
  ) {
    val rawX = chunk.minBlockX + drawX
    val z = chunk.minBlockZ + 8
    val draws = listOf(drawX, 8)
  }

  private val probes =
    listOf(Probe(ChunkPos(4, 0), 15, 78, false), Probe(ChunkPos(3, 0), 0, 49, true))
  private val horse = EntityTypes.HORSE

  fun run(context: ClientGameTestContext, server: TestServerContext, constrained: Boolean) {
    server.runCommand("time set noon")
    server.runOnServer(
      FailableConsumer<MinecraftServer, Exception> { server ->
        probes.forEach { preparePlatform(server.overworld(), it) }
      }
    )
    context.waitTicks(20)
    server.runOnServer(
      FailableConsumer<MinecraftServer, Exception> { server ->
        val level = server.overworld()
        if (constrained) probes.forEach { verifyRegions(level, it) }
        else check(DimensionContext.get("minecraft:overworld") == null)
        val biome = horseBiome(level)
        val results = probes.map { spawn(level, biome, constrained, it) }
        probes.zip(results).forEach { (probe, inserted) ->
          val expected =
            if (constrained && !probe.allowed) emptyList()
            else listOf(BlockPos(probe.finalX, groundY(level) + 1, probe.z))
          assertEquals(
            expected,
            inserted,
            "Final ownership ${probe.rawX} -> ${probe.finalX}, constrained=$constrained",
          )
        }
      }
    )
  }

  private fun groundY(level: ServerLevel) = level.maxY - 6

  // Both worlds receive the same two sunlit platforms across chunk boundaries.
  private fun preparePlatform(level: ServerLevel, probe: Probe) {
    val groundY = groundY(level)
    level.getChunk(probe.chunk.x, probe.chunk.z)
    for (x in probe.rawX - 2..probe.rawX + 2) {
      for (pz in probe.z - 2..probe.z + 2) {
        level.setBlockAndUpdate(BlockPos(x, groundY, pz), Blocks.GRASS_BLOCK.defaultBlockState())
        for (y in groundY + 1..level.maxY) {
          level.setBlockAndUpdate(BlockPos(x, y, pz), Blocks.AIR.defaultBlockState())
        }
      }
    }
  }

  private fun horseBiome(level: ServerLevel): Holder<Biome> {
    val plains =
      level.registryAccess().lookupOrThrow(Registries.BIOME).getOrThrow(Biomes.PLAINS).value()
    val spawns =
      MobSpawnSettings.Builder()
        .addSpawn(MobCategory.CREATURE, 1, MobSpawnSettings.SpawnerData(horse, 1, 1))
        .creatureGenerationProbability(0.5f)
        .build()
    return Holder.direct(
      Biome.BiomeBuilder()
        .hasPrecipitation(plains.hasPrecipitation())
        .temperature(plains.baseTemperature)
        .downfall(0.4f)
        .putAttributes(plains.attributes)
        .specialEffects(plains.specialEffects)
        .generationSettings(plains.generationSettings)
        .mobSpawnSettings(spawns)
        .build()
    )
  }

  private fun verifyRegions(level: ServerLevel, probe: Probe) {
    val access = level.getChunk(probe.chunk.x, probe.chunk.z) as ChunkAccessExtender
    val context = checkNotNull(access.`terrasect$getContext`())
    val dimension = checkNotNull(context.dimensionContext)
    assertTrue(dimension === DimensionContext.get("minecraft:overworld"))
    val lookup = checkNotNull(dimension.mobLookup)
    val raw = checkNotNull(context.getRegion(probe.rawX, probe.z))
    val final = checkNotNull(context.getRegion(probe.finalX, probe.z))
    log.info(
      "[wide-mob] rawX={} region={} finalX={} region={}",
      probe.rawX,
      raw.name,
      probe.finalX,
      final.name,
    )
    assertEquals(if (probe.allowed) "horse_blocked" else "horse_allowed", raw.name)
    assertEquals(if (probe.allowed) "horse_allowed" else "horse_blocked", final.name)
    assertEquals(!probe.allowed, lookup.allowSpawn(raw, horse))
    assertEquals(probe.allowed, lookup.allowSpawn(final, horse))
    assertTrue(
      !lookup.allowSpawn(raw, EntityTypes.ZOMBIE) && !lookup.allowSpawn(final, EntityTypes.ZOMBIE)
    )
  }

  private fun spawn(
    level: ServerLevel,
    biome: Holder<Biome>,
    constrained: Boolean,
    probe: Probe,
  ): List<BlockPos> {
    val y = groundY(level) + 1
    val rawX = probe.rawX
    val z = probe.z
    assertEquals(
      y,
      level.getHeight(SpawnPlacements.getHeightmapType(horse), rawX, z),
      "Fixture platform height",
    )
    val bounds = AABB(rawX - 3.0, y - 1.0, z - 3.0, rawX + 3.0, y + 3.0, z + 3.0)
    val before =
      level.getEntitiesOfClass(Horse::class.java, bounds) { true }.map { it.uuid }.toSet()
    val random = HorseSpawnRandom(probe.draws)
    NaturalSpawner.spawnMobsForChunkGeneration(level, biome, probe.chunk, random)
    assertEquals(
      probe.draws,
      random.coordinateDraws,
      "Native group must consume one exact x/z pair",
    )
    val inserted = level.getEntitiesOfClass(Horse::class.java, bounds) { it.uuid !in before }
    val positions = inserted.map { it.blockPosition() }
    log.info(
      "[wide-mob] constrained={} draws={} native insertions={}",
      constrained,
      random.coordinateDraws,
      inserted.map { "${it.uuid}@${it.blockPosition()}" },
    )
    inserted.forEach { it.discard() }
    return positions
  }
}

// Select one native group, script one x/z pair and stationary retries, then end the group loop.
private class HorseSpawnRandom(
  private val draws: List<Int>,
  private val delegate: RandomSource = RandomSource.create(42L),
) : RandomSource by delegate {
  private var firstFloat = true
  val coordinateDraws = mutableListOf<Int>()

  override fun nextFloat(): Float =
    if (firstFloat) {
      firstFloat = false
      0f
    } else 0.99f

  override fun nextInt(bound: Int): Int =
    when (bound) {
      16 -> draws[coordinateDraws.size].also { coordinateDraws.add(it) }
      1,
      5 -> 0
      else -> delegate.nextInt(bound)
    }
}
//?}
