//? if latest {
package terrasect.gametest

import kotlin.math.abs
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext
import net.minecraft.core.BlockPos
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.entity.EntityTypes
import net.minecraft.world.entity.Mob
import net.minecraft.world.entity.MobCategory
import net.minecraft.world.level.LightLayer
import net.minecraft.world.level.NaturalSpawner
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.AABB
import org.apache.commons.lang3.function.FailableConsumer
import org.slf4j.LoggerFactory
import terrasect.extender.ChunkAccessExtender
import terrasect.generation.DimensionContext

private val log = LoggerFactory.getLogger("JockeyAudit")

@Suppress("UnstableApiUsage")
internal object JockeyAudit {
  private const val X = 8
  private const val Z = 72

  private fun floor(level: ServerLevel) = level.maxY - 6

  fun run(context: ClientGameTestContext, server: TestServerContext, constrained: Boolean): Int {
    server.runOnServer(FailableConsumer<MinecraftServer, Exception> { prepare(it.overworld()) })
    context.waitTicks(20)
    var passengers = -1
    server.runOnServer(
      FailableConsumer<MinecraftServer, Exception> { game ->
        val level = game.overworld()
        val y = floor(level) + 1
        game.playerList.players[0].teleportTo(X.toDouble(), y.toDouble(), 32.0)
        val room = AABB(X - 5.0, y.toDouble(), Z - 5.0, X + 6.0, y + 4.0, Z + 6.0)
        level.getEntitiesOfClass(Mob::class.java, room) { true }.forEach { it.discard() }
        val result = checkNotNull((0L..63L).firstNotNullOfOrNull { spawn(level, constrained, it) }) {
          "inconclusive: no native spider insertion in the dark room"
        }
        log.info(
          "jockey constrained={} selection seed={} position={} passengers={}",
          constrained, result.seed, result.position, result.passengers,
        )
        passengers = result.passengers
      }
    )
    check(passengers >= 0)
    return passengers
  }

  private fun prepare(level: ServerLevel) {
    level.getChunk(0, 4)
    val ground = floor(level)
    val positions = BlockPos.betweenClosed(BlockPos(X - 5, ground, Z - 5), BlockPos(X + 5, ground + 5, Z + 5))
    for (pos in positions) {
      val side = abs(pos.x - X) == 5 || abs(pos.z - Z) == 5
      val wall = side || pos.y == ground || pos.y == ground + 5
      val block = if (wall) Blocks.STONE else Blocks.AIR
      level.setBlockAndUpdate(pos, block.defaultBlockState())
    }
  }

  private data class Result(val seed: Long, val position: BlockPos, val passengers: Int)

  private fun verifyCandidate(level: ServerLevel, pos: BlockPos, constrained: Boolean) {
    check(level.getBrightness(LightLayer.SKY, pos) == 0 && level.getBrightness(LightLayer.BLOCK, pos) == 0)
    val native = level.chunkSource.generator.getMobsAt(
      level.getBiome(pos), level.structureManager(), MobCategory.MONSTER, pos,
    )
    check(native.unwrap().any { it.value().type() == EntityTypes.SPIDER })
    if (constrained) {
      val context = checkNotNull((level.getChunk(0, 4) as ChunkAccessExtender).`terrasect$getContext`())
      val dimension = checkNotNull(context.dimensionContext)
      check(dimension === DimensionContext.get("minecraft:overworld"))
      val region = checkNotNull(context.getRegion(pos.x, pos.z))
      val lookup = checkNotNull(dimension.mobLookup)
      check(lookup.allowSpawn(region, EntityTypes.SPIDER) && !lookup.allowSpawn(region, EntityTypes.SKELETON))
    } else check(DimensionContext.get("minecraft:overworld") == null)
  }

  private fun spawn(level: ServerLevel, constrained: Boolean, seed: Long): Result? {
    val chunk = level.getChunk(0, 4)
    val start = BlockPos(X, floor(level) + 1, Z)
    var accepted: BlockPos? = null
    var inserted: Mob? = null
    level.getRandom().setSeed(seed)
    NaturalSpawner.spawnCategoryForPosition(
      MobCategory.MONSTER, level, chunk, start,
      { type, pos, _ ->
        val inside = abs(pos.x - X) <= 2 && abs(pos.z - Z) <= 2
        if (accepted == null && type == EntityTypes.SPIDER && inside) {
          verifyCandidate(level, pos, constrained)
          accepted = pos.immutable()
          level.getRandom().setSeed(32L)
          true
        } else false
      },
      { mob, _ -> inserted = mob },
    )
    val spider = inserted ?: return null
    val riders = spider.passengers
    try {
      check(spider.type == EntityTypes.SPIDER && spider.blockPosition() == accepted)
      check(level.getEntity(spider.uuid) === spider)
      check(riders.all { it.type == EntityTypes.SKELETON && it.vehicle === spider && level.getEntity(it.uuid) === it })
      return Result(seed, spider.blockPosition(), riders.size)
    } finally {
      riders.forEach { it.discard() }
      spider.discard()
    }
  }
}
//?}
