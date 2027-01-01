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
  private val chunk = ChunkPos(2, 0)
  private val rawX = chunk.minBlockX + 15
  private val finalX = chunk.minBlockX + 14
  private val z = chunk.minBlockZ + 8
  private val horse = EntityTypes.HORSE

  fun run(context: ClientGameTestContext, server: TestServerContext, constrained: Boolean) {
    server.runCommand("time set noon")
    server.runOnServer(
      FailableConsumer<MinecraftServer, Exception> { preparePlatform(it.overworld()) }
    )
    context.waitTicks(20)
    server.runOnServer(
      FailableConsumer<MinecraftServer, Exception> { server ->
        val level = server.overworld()
        if (constrained) verifyRegions(level)
        else check(DimensionContext.get("minecraft:overworld") == null)
        val inserted = spawn(level, horseBiome(level), constrained)
        if (constrained) {
          assertTrue(
            inserted.isEmpty(),
            "Chunk population must reject the blocked final position; inserted=$inserted",
          )
        } else {
          assertEquals(
            listOf(BlockPos(finalX, groundY(level) + 1, z)),
            inserted,
            "Inconclusive fixture: vanilla must insert the boundary horse at the clamped position",
          )
        }
      }
    )
  }

  private fun groundY(level: ServerLevel) = level.maxY - 6

  // Both worlds receive the same sunlit platform across the chunk boundary.
  private fun preparePlatform(level: ServerLevel) {
    val groundY = groundY(level)
    level.getChunk(chunk.x, chunk.z)
    for (x in rawX - 2..rawX + 2) {
      for (pz in z - 2..z + 2) {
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

  private fun verifyRegions(level: ServerLevel) {
    val access = level.getChunk(chunk.x, chunk.z) as ChunkAccessExtender
    val context = checkNotNull(access.`terrasect$getContext`())
    val dimension = checkNotNull(context.dimensionContext)
    assertTrue(dimension === DimensionContext.get("minecraft:overworld"))
    val lookup = checkNotNull(dimension.mobLookup)
    val raw = checkNotNull(context.getRegion(rawX, z))
    val final = checkNotNull(context.getRegion(finalX, z))
    log.info("[wide-mob] rawX={} region={} finalX={} region={}", rawX, raw.name, finalX, final.name)
    assertEquals("horse_allowed", raw.name)
    assertEquals("horse_blocked", final.name)
    assertTrue(lookup.allowSpawn(raw, horse) && !lookup.allowSpawn(final, horse))
    assertTrue(
      !lookup.allowSpawn(raw, EntityTypes.ZOMBIE) && !lookup.allowSpawn(final, EntityTypes.ZOMBIE)
    )
  }

  private fun spawn(
    level: ServerLevel,
    biome: Holder<Biome>,
    constrained: Boolean,
  ): List<BlockPos> {
    val y = groundY(level) + 1
    assertEquals(
      y,
      level.getHeight(SpawnPlacements.getHeightmapType(horse), rawX, z),
      "Fixture platform height",
    )
    val bounds = AABB(rawX - 3.0, y - 1.0, z - 3.0, rawX + 3.0, y + 3.0, z + 3.0)
    val before =
      level.getEntitiesOfClass(Horse::class.java, bounds) { true }.map { it.uuid }.toSet()
    val random = HorseSpawnRandom()
    NaturalSpawner.spawnMobsForChunkGeneration(level, biome, chunk, random)
    assertEquals(
      listOf(15, 8),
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
private class HorseSpawnRandom(private val delegate: RandomSource = RandomSource.create(42L)) :
  RandomSource by delegate {
  private var firstFloat = true
  val coordinateDraws = mutableListOf<Int>()

  override fun nextFloat(): Float =
    if (firstFloat) {
      firstFloat = false
      0f
    } else 0.99f

  override fun nextInt(bound: Int): Int =
    when (bound) {
      16 -> listOf(15, 8)[coordinateDraws.size].also { coordinateDraws.add(it) }
      1,
      5 -> 0
      else -> delegate.nextInt(bound)
    }
}
//?}
