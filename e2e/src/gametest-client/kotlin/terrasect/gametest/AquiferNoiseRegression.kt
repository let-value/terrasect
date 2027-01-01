//? if latest {
package terrasect.gametest

import kotlin.math.abs
import net.minecraft.server.MinecraftServer
import net.minecraft.util.Mth
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.levelgen.Aquifer
import net.minecraft.world.level.levelgen.DensityFunction
import org.slf4j.LoggerFactory
import terrasect.definition.Region
import terrasect.definition.NoiseConstraints
import terrasect.generation.ChunkContext
import terrasect.generation.DimensionContext

internal fun checkAquiferNoiseAnchors(server: MinecraftServer) {
  val baseline = detachedAquifer(server)
  val points = listOf(AquiferPoint(-1, -41, -17), AquiferPoint(0, 0, 0), AquiferPoint(64, 40, 63))
  points.forEachIndexed { index, point ->
    checkSpread(server, baseline, point, 1.25 + index * 0.5)
    checkLava(server, baseline, point, 0.75 + index * 0.5)
  }
}

private data class AquiferPoint(val x: Int, val y: Int, val z: Int) {
  fun atScale(scale: Int) = DensityFunction.SinglePointContext(
    Math.floorDiv(x, scale), Math.floorDiv(y, 40), Math.floorDiv(z, scale),
  )
}

private fun detachedAquifer(
  server: MinecraftServer,
  cell: DensityFunction.SinglePointContext? = null,
  scale: Int = 1,
  rule: Pair<String, Double>? = null,
): Aquifer {
  val level = server.overworld()
  val children = if (rule == null) emptySet() else setOf(
    Region("probe", 10000, emptySet(), noise = NoiseConstraints.builder()
      .blendWidth(0f).densityFunction(rule.first) { it.add(rule.second) }.build()),
  )
  val root = Region("root", 10000, children)
  val dimension = DimensionContext(
    "detached-aquifer", "minecraft:overworld", level.seed, root,
    level.chunkSource.randomState().sampler(), null, emptyList(), server.registryAccess(),
  )
  check(dimension.traverser.traverse(-257, -257).region === root)
  val local = ChunkContext().apply {
    dimensionContext = dimension
    originX = -128
    originZ = -128
    width = 257
    height = 257
    regions = arrayOfNulls<Region>(width * height)
    distances = FloatArray(width * height) { -1f }
    cell?.let {
      regions!![idx(it.blockX() * scale, it.blockZ() * scale)] = root.children.single()
    }
  }
  val aquifer = detachedNoiseChunk(server, local).aquifer()
  check(aquifer.javaClass.name == "net.minecraft.world.level.levelgen.Aquifer\$NoiseBasedAquifer")
  return aquifer
}

private fun Aquifer.rawNoise(field: String, cell: DensityFunction.SinglePointContext): Double {
  val density = javaClass.getDeclaredField(field).apply { isAccessible = true }
  return (density.get(this) as DensityFunction).compute(cell)
}

private fun Aquifer.surface(point: AquiferPoint, cap: Int): Int {
  val method = javaClass.getDeclaredMethod(
    "computeRandomizedFluidSurfaceLevel", Int::class.javaPrimitiveType,
    Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
  ).apply { isAccessible = true }
  return method.invoke(this, point.x, point.y, point.z, cap) as Int
}

private fun Aquifer.fluid(point: AquiferPoint): BlockState {
  val method = javaClass.getDeclaredMethod(
    "computeFluidType", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
    Int::class.javaPrimitiveType, Aquifer.FluidStatus::class.java, Int::class.javaPrimitiveType,
  ).apply { isAccessible = true }
  val water = Aquifer.FluidStatus(-20, Blocks.WATER.defaultBlockState())
  return method.invoke(this, point.x, point.y, point.z, water, -20) as BlockState
}

private fun checkSpread(server: MinecraftServer, baseline: Aquifer, point: AquiferPoint, marker: Double) {
  val cell = point.atScale(16)
  val key = "fluidLevelSpreadNoise"
  val raw = baseline.rawNoise(key, cell)
  val tagged = detachedAquifer(server, cell, 16, key to marker)
  val actual = tagged.rawNoise(key, cell)
  val middle = cell.blockY() * 40 + 20
  val expected = middle + Mth.quantize((raw + marker) * 10.0, 3)
  val expectedBaseline = middle + Mth.quantize(raw * 10.0, 3)
  val surface = tagged.surface(point, Int.MAX_VALUE)
  val original = baseline.surface(point, Int.MAX_VALUE)
  val capped = tagged.surface(point, expected - 1)
  LoggerFactory.getLogger("AquiferNoiseRegression").info(
    "spread point={} cell={} raw={} tagged={} marker={} surface={} baseline={} capped={}",
    point, cell, raw, actual, marker, surface, original, capped,
  )
  check(raw.isFinite() && abs(actual - raw - marker) < 1e-9) { "spread wrong anchor or transform: $point" }
  check(original == expectedBaseline && surface == expected && capped == expected - 1) {
    "spread surface quantization or cap mismatch: $point"
  }
}

private fun checkLava(server: MinecraftServer, baseline: Aquifer, point: AquiferPoint, marker: Double) {
  val cell = point.atScale(64)
  val key = "lavaNoise"
  val raw = baseline.rawNoise(key, cell)
  val delta = if (abs(raw) > 0.3) 0.2 - raw else marker
  val tagged = detachedAquifer(server, cell, 64, key to delta)
  val actual = tagged.rawNoise(key, cell)
  val fluid = tagged.fluid(point)
  val original = baseline.fluid(point)
  LoggerFactory.getLogger("AquiferNoiseRegression").info(
    "lava point={} cell={} raw={} tagged={} marker={} fluid={} baseline={}",
    point, cell, raw, actual, delta, fluid, original,
  )
  check(raw.isFinite() && abs(actual - raw - delta) < 1e-9) { "lava wrong anchor or transform: $point" }
  check(original != fluid && original == expectedFluid(raw) && fluid == expectedFluid(raw + delta)) {
    "lava fluid threshold mismatch: $point"
  }
}

private fun expectedFluid(raw: Double): BlockState =
  if (abs(raw) > 0.3) Blocks.LAVA.defaultBlockState() else Blocks.WATER.defaultBlockState()
//?} else {
/*package terrasect.gametest

import net.minecraft.server.MinecraftServer

internal fun checkAquiferNoiseAnchors(server: MinecraftServer) = Unit
*///?}
