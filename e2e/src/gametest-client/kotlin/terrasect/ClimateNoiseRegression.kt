//? if latest {
package terrasect.gametest

import java.util.function.Supplier
import net.minecraft.server.MinecraftServer
import net.minecraft.world.level.biome.Climate
import net.minecraft.world.level.chunk.ChunkAccess
import net.minecraft.world.level.chunk.LevelChunk
import net.minecraft.world.level.levelgen.Aquifer
import net.minecraft.world.level.levelgen.DensityFunctions
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator
import net.minecraft.world.level.levelgen.NoiseChunk
import net.minecraft.world.level.levelgen.NoiseRouter
import net.minecraft.world.level.levelgen.blending.Blender
import terrasect.definition.RegionRegistry
import terrasect.extender.ChunkAccessExtender
import terrasect.extender.ClimateSamplerExtender
import terrasect.extender.NoiseChunkExtender
import terrasect.generation.ChunkContext
import terrasect.generation.DimensionContext
import kotlin.math.abs

internal fun checkClimateNoiseAppliedOnce(server: MinecraftServer) {
  val level = server.overworld()
  val random = level.chunkSource.randomState()
  val generator = level.chunkSource.generator as NoiseBasedChunkGenerator
  val settings = generator.generatorSettings().value()
  val pickerField = NoiseBasedChunkGenerator::class.java.getDeclaredField("globalFluidPicker")
  pickerField.isAccessible = true
  val picker = (pickerField.get(generator) as Supplier<*>).get() as Aquifer.FluidPicker
  val markerClass = Class.forName("net.minecraft.world.level.levelgen.DensityFunctions\$BeardifierMarker")
  val marker = markerClass.enumConstants.single() as DensityFunctions.BeardifierOrMarker
  val contextField = ChunkAccess::class.java.getDeclaredField("terrasect\$context")
  contextField.isAccessible = true
  val samplerMethod =
    NoiseChunk::class.java.getDeclaredMethod("cachedClimateSampler", NoiseRouter::class.java, List::class.java)
  samplerMethod.isAccessible = true

  fun sample(rules: Map<String, Double>): Long {
    val registry = RegionRegistry()
    registry.region("probe").noise {
      blendWidth(0f)
      rules.forEach { (key, delta) -> densityFunction(key) { it.add(delta) } }
    }
    val region = registry.buildTree("probe")
    val dimension =
      DimensionContext(
        "detached-probe", "minecraft:overworld", level.seed, region, random.sampler(), null,
        emptyList(), server.registryAccess(),
      )
    val local = ChunkContext().apply {
      dimensionContext = dimension
      originX = -2
      originZ = -2
      width = 20
      height = 20
      regions = Array(width * height) { region }
      distances = FloatArray(width * height) { -1f }
    }
    val detached = LevelChunk(level, level.getChunk(0, 0).pos)
    contextField.set(detached, local)
    check((detached as ChunkAccessExtender).`terrasect$getContext`() === local)
    val chunk = NoiseChunk.forChunk(detached, random, marker, settings, picker, Blender.empty())
    check((chunk as NoiseChunkExtender).`terrasect$getChunk`().`terrasect$getContext`() === local)
    val sampler = samplerMethod.invoke(chunk, random.router(), settings.spawnTarget()) as Climate.Sampler
    check((sampler as ClimateSamplerExtender).`terrasect$getNoiseChunk`() === chunk)
    return sampler.sample(2, 16, 2).continentalness().toLong()
  }

  val baseline = sample(emptyMap())
  val neutral = sample(mapOf("minecraft:overworld/continents" to 0.0))
  val qualified = sample(mapOf("minecraft:overworld/continents" to 0.125))
  val path = sample(mapOf("overworld/continents" to 0.125))
  val short = sample(mapOf("continents" to 0.5))
  val collision = sample(mapOf("minecraft:overworld/continents" to 0.125, "continents" to 0.5))
  check(neutral == baseline) { "neutral climate changed baseline: $baseline -> $neutral" }
  check(abs(qualified - baseline - 1250) <= 1 && abs(path - baseline - 1250) <= 1) {
    "climate key binding changed: $baseline -> $qualified/$path"
  }
  check(abs(short - baseline - 5000) <= 1) { "short climate applied more than once: $baseline -> $short" }
  check(abs(collision - baseline - 1250) <= 1) { "climate key precedence changed: $baseline -> $collision" }
}
//?} else {
/*package terrasect.gametest

import net.minecraft.server.MinecraftServer

@Suppress("UNUSED_PARAMETER")
internal fun checkClimateNoiseAppliedOnce(server: MinecraftServer) = Unit
*///?}
