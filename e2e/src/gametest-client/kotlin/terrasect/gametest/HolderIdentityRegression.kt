//? if latest {
package terrasect.gametest

import com.mojang.serialization.Lifecycle
import java.util.Collections
import java.util.IdentityHashMap
import java.util.function.Supplier
import net.minecraft.core.Holder
import net.minecraft.core.MappedRegistry
import net.minecraft.core.Registry
import net.minecraft.core.registries.Registries
import net.minecraft.resources.Identifier
import net.minecraft.server.MinecraftServer
import net.minecraft.world.level.biome.Climate
import net.minecraft.world.level.chunk.ChunkAccess
import net.minecraft.world.level.chunk.LevelChunk
import net.minecraft.world.level.levelgen.Aquifer
import net.minecraft.world.level.levelgen.DensityFunction
import net.minecraft.world.level.levelgen.DensityFunctions
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator
import net.minecraft.world.level.levelgen.NoiseChunk
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings
import net.minecraft.world.level.levelgen.NoiseRouter
import net.minecraft.world.level.levelgen.RandomState
import net.minecraft.world.level.levelgen.blending.Blender
import org.slf4j.LoggerFactory
import terrasect.definition.RegionRegistry
import terrasect.extender.ChunkAccessExtender
import terrasect.extender.ClimateSamplerExtender
import terrasect.extender.DensityFunctionHolderExtender
import terrasect.extender.NoiseChunkExtender
import terrasect.generation.ChunkContext
import terrasect.generation.DimensionContext

private val holderLog = LoggerFactory.getLogger("HolderIdentityRegression")

private data class HolderRow(
  val name: String,
  val router: NoiseRouter,
  val expectedTemperature: Long,
  val expectedHumidity: Long,
  val constrained: Boolean = true,
)

internal fun checkRegisteredHolderIdentity(server: MinecraftServer) {
  val (equalA, equalB) = registeredConstants(0.25)
  val (unequalA, unequalB) = registeredConstants(0.375)
  val equalAB = constantRouter(equalA, equalB)
  val equalBA = constantRouter(equalB, equalA)
  val rows = listOf(
    HolderRow("equal-AB", equalAB, 3750, 7500),
    HolderRow("equal-BA", equalBA, 7500, 3750),
    HolderRow("unequal-AB", constantRouter(unequalA, unequalB), 3750, 8750),
    HolderRow("unequal-BA", constantRouter(unequalB, unequalA), 8750, 3750),
    HolderRow("neutral", equalAB, 2500, 2500, false),
  )
  val failures = rows.mapNotNull { runHolderRow(server, it, true) }.toMutableList()
  failures += rows.mapNotNull { runHolderRow(server, it, false) }
  checkMappedHolderEquality(equalA, equalB, unequalB)
  check(failures.isEmpty()) { "registered density holder identity mismatches: $failures" }
  checkSharedCacheReuse(server, equalA, equalB)
}

private fun checkSharedCacheReuse(server: MinecraftServer, keyed: DensityFunction, inner: DensityFunction) {
  val level = server.overworld()
  val generator = level.chunkSource.generator as NoiseBasedChunkGenerator
  val cacheClass = Class.forName("net.minecraft.world.level.levelgen.NoiseChunk\$CacheOnce")
  val lastArray = cacheClass.getDeclaredField("lastArray").apply { isAccessible = true }
  val wrapped = NoiseChunk::class.java.getDeclaredField("wrapped").apply { isAccessible = true }
  val full = NoiseChunk::class.java.getDeclaredField("fullNoiseDensity").apply { isAccessible = true }
  val registry = MappedRegistry<DensityFunction>(Registries.DENSITY_FUNCTION, Lifecycle.stable())
  val outer = Registry.registerForHolder(registry, Identifier.fromNamespaceAndPath("probe_a", "equal"), inner)
  registry.freeze()
  val nested: DensityFunction = DensityFunctions.HolderHolder(outer)
  val rows = listOf(
    Triple("native", DensityFunctions.constant(0.25), false),
    Triple("keyed-neutral", keyed, false),
    Triple("keyed-bound", keyed, true),
    Triple("keyed-nested", nested, true),
  )
  for ((name, input, constrained) in rows) {
    val marker = DensityFunctions.cacheOnce(input)
    val router = constantRouter(finalDensity = DensityFunctions.add(marker, marker))
    val settings = syntheticSettings(generator.generatorSettings().value(), router)
    val random = RandomState.create(settings, server.registryAccess().lookupOrThrow(Registries.NOISE), level.seed)
    val add = random.router().finalDensity() as DensityFunctions.TwoArgumentSimpleFunction
    check(add.argument1() === add.argument2())
    val seededInput = (add.argument1() as DensityFunctions.MarkerOrMarked).wrapped()
    check(holderKey(seededInput) == holderKey(input))
    if (input === nested) {
      check(holderKey((seededInput as DensityFunctions.HolderHolder).function().value()) == holderKey(inner))
    }
    val local = holderChunkContext(server, random, constrained)
    val binding = local.dimensionContext?.noiseRegistry?.bind("probe_a:equal")
    check((binding != null) == constrained)
    if (binding != null) check(binding.get(local.dimensionContext!!.root)?.transform?.apply(0.25) == 0.375)
    val chunk = detachedHolderChunk(server, random, settings, local)
    val caches = Collections.newSetFromMap(IdentityHashMap<Any, Boolean>())
    (wrapped.get(chunk) as Map<*, *>).values.filterNotNull().filter(cacheClass::isInstance).forEach(caches::add)
    val density = full.get(chunk) as DensityFunction
    val width = settings.noiseSettings().cellWidth
    val values = DoubleArray(width * width * settings.noiseSettings().cellHeight)
    val expected = if (input === nested) 1.75 else if (constrained) 0.75 else 0.5
    chunk.initializeForFirstCellX()
    try {
      chunk.advanceCellX(0)
      check(caches.isNotEmpty() && caches.none { lastArray.get(it) != null })
      chunk.selectCellYZ(0, 0)
      val populated = caches.count { lastArray.get(it) != null }
      val scalar = density.compute(chunk.forIndex(0))
      density.fillArray(values, chunk)
      holderLog.info(
        "cache reuse row={} key={} cacheObjects={} cellPopulated={} scalar={} bulkRange={}..{} expected={}",
        name, holderKey(seededInput), caches.size, populated, scalar, values.min(), values.max(), expected,
      )
      check(populated > 0) { "native cell did not populate CacheOnce: $name" }
      check(scalar == expected && values.all { it == expected })
    } finally {
      chunk.stopInterpolation()
    }
  }
}

private fun registeredConstants(bValue: Double): Pair<DensityFunction, DensityFunction> {
  val registry = MappedRegistry<DensityFunction>(Registries.DENSITY_FUNCTION, Lifecycle.stable())
  val a: DensityFunction = DensityFunctions.constant(0.25)
  val b: DensityFunction = DensityFunctions.constant(bValue)
  val aHolder = Registry.registerForHolder(registry, Identifier.fromNamespaceAndPath("probe_a", "equal"), a)
  val bHolder = Registry.registerForHolder(registry, Identifier.fromNamespaceAndPath("probe_b", "equal"), b)
  registry.freeze()
  holderLog.info(
    "registered holders {} / {}, values identity={} equal={}",
    aHolder.key(), bHolder.key(), a === b, a == b,
  )
  check(aHolder !== bHolder && aHolder.key() != bHolder.key() && a !== b)
  check(aHolder.value() === a && bHolder.value() === b)
  check((a == b) == (bValue == 0.25))
  val aRoot: DensityFunction = DensityFunctions.HolderHolder(aHolder)
  val bRoot: DensityFunction = DensityFunctions.HolderHolder(bHolder)
  val aKey = holderKey(aRoot)
  val bKey = holderKey(bRoot)
  holderLog.info("registered holder captured keys: A={} B={}", aKey, bKey)
  check(aKey == "probe_a:equal" && bKey == "probe_b:equal") {
    "invalid holder fixture: captured keys A=$aKey B=$bKey"
  }
  return aRoot to bRoot
}

private fun constantRouter(
  temperature: DensityFunction = DensityFunctions.constant(0.0),
  vegetation: DensityFunction = DensityFunctions.constant(0.0),
  finalDensity: DensityFunction = DensityFunctions.constant(0.0),
): NoiseRouter {
  val zero = DensityFunctions.constant(0.0)
  return NoiseRouter(zero, zero, zero, zero, temperature, vegetation, zero, zero,
    zero, zero, zero, finalDensity, zero, zero, zero)
}

private fun syntheticSettings(base: NoiseGeneratorSettings, router: NoiseRouter): NoiseGeneratorSettings =
  NoiseGeneratorSettings(
    base.noiseSettings(), base.defaultBlock(), base.defaultFluid(), router, base.surfaceRule(),
    base.spawnTarget(), base.seaLevel(), base.disableMobGeneration(), base.aquifersEnabled(),
    base.oreVeinsEnabled(), base.useLegacyRandomSource(),
  )

private fun holderKey(root: DensityFunction): String? =
  (root as? DensityFunctionHolderExtender)?.`terrasect$getKey`()

private fun checkMappedHolderEquality(a: DensityFunction, b: DensityFunction, otherB: DensityFunction) {
  val visitor = DensityFunction.Visitor { it }
  val mappedA = a.mapAll(visitor)
  val mappedAgain = a.mapAll(visitor)
  val mappedB = b.mapAll(visitor)
  val mappedOtherB = otherB.mapAll(visitor)
  val keylessA: DensityFunction = DensityFunctions.HolderHolder(Holder.direct(DensityFunctions.constant(0.25)))
  val keylessB: DensityFunction = DensityFunctions.HolderHolder(Holder.direct(DensityFunctions.constant(0.25)))
  check(holderKey(mappedA) == "probe_a:equal" && holderKey(mappedB) == "probe_b:equal")
  check(mappedA !== mappedAgain && mappedA == mappedAgain && mappedA.hashCode() == mappedAgain.hashCode())
  check(mappedA != mappedB && mappedB != mappedA)
  check(holderKey(mappedOtherB) == holderKey(mappedB) && mappedB != mappedOtherB)
  check(holderKey(keylessA) == null && holderKey(keylessB) == null)
  check(keylessA == keylessB && keylessA.hashCode() == keylessB.hashCode())
  check(keylessA != mappedA && mappedA != keylessA)
  check(DensityFunctions.flatCache(mappedA) != DensityFunctions.flatCache(mappedB))
}

private fun runHolderRow(server: MinecraftServer, row: HolderRow, seedHolders: Boolean): String? {
  val level = server.overworld()
  val generator = level.chunkSource.generator as NoiseBasedChunkGenerator
  val settings = syntheticSettings(
    generator.generatorSettings().value(), if (seedHolders) row.router else constantRouter(),
  )
  val random = RandomState.create(settings, server.registryAccess().lookupOrThrow(Registries.NOISE), level.seed)
  val seeded = random.router()
  val input = if (seedHolders) seeded else row.router
  val temperatureKey = holderKey(input.temperature())
  val humidityKey = holderKey(input.vegetation())
  val keysMatch =
    temperatureKey == holderKey(row.router.temperature()) &&
      humidityKey == holderKey(row.router.vegetation())
  val local = holderChunkContext(server, random, row.constrained)
  val chunk = detachedHolderChunk(server, random, settings, local)
  val samplerMethod =
    NoiseChunk::class.java.getDeclaredMethod("cachedClimateSampler", NoiseRouter::class.java, List::class.java)
  samplerMethod.isAccessible = true
  val sampler = samplerMethod.invoke(chunk, input, settings.spawnTarget()) as Climate.Sampler
  val attached = (sampler as ClimateSamplerExtender).`terrasect$getNoiseChunk`() === chunk
  val point = sampler.sample(2, 16, 2)
  holderLog.info(
    "holder row={} seedHolders={} inputKeys={}/{} keysMatch={} attached={} sampled={}/{} expected={}/{}",
    row.name, seedHolders, temperatureKey, humidityKey, keysMatch, attached,
    point.temperature(), point.humidity(), row.expectedTemperature, row.expectedHumidity,
  )
  val matched = point.temperature() == row.expectedTemperature && point.humidity() == row.expectedHumidity
  return if (keysMatch && attached && matched) null
  else "${row.name} seedHolders=$seedHolders keysMatch=$keysMatch attached=$attached " +
    "sampled=${point.temperature()}/${point.humidity()}"
}

private fun holderChunkContext(server: MinecraftServer, random: RandomState, constrained: Boolean): ChunkContext {
  val level = server.overworld()
  val registry = RegionRegistry()
  registry.region("probe").noise {
    blendWidth(0f)
    if (constrained) {
      densityFunction("probe_a:equal") { it.add(0.125) }
      densityFunction("probe_b:equal") { it.add(0.5) }
    }
  }
  val region = registry.buildTree("probe")
  val dimension = DimensionContext(
    "detached-holder", "minecraft:overworld", level.seed, region, random.sampler(),
    null, emptyList(), server.registryAccess(),
  )
  return ChunkContext().apply {
    dimensionContext = dimension
    originX = -2
    originZ = -2
    width = 20
    height = 20
    regions = Array(width * height) { region }
    distances = FloatArray(width * height) { -1f }
  }
}

private fun detachedHolderChunk(
  server: MinecraftServer,
  random: RandomState,
  settings: NoiseGeneratorSettings,
  local: ChunkContext,
): NoiseChunk {
  val level = server.overworld()
  val generator = level.chunkSource.generator as NoiseBasedChunkGenerator
  val pickerField = NoiseBasedChunkGenerator::class.java.getDeclaredField("globalFluidPicker")
  pickerField.isAccessible = true
  val picker = (pickerField.get(generator) as Supplier<*>).get() as Aquifer.FluidPicker
  val markerClass = Class.forName("net.minecraft.world.level.levelgen.DensityFunctions\$BeardifierMarker")
  val marker = markerClass.enumConstants.single() as DensityFunctions.BeardifierOrMarker
  val contextField = ChunkAccess::class.java.getDeclaredField("terrasect\$context")
  contextField.isAccessible = true
  val detached = LevelChunk(level, level.getChunk(0, 0).pos)
  contextField.set(detached, local)
  check((detached as ChunkAccessExtender).`terrasect$getContext`() === local)
  val chunk = NoiseChunk.forChunk(detached, random, marker, settings, picker, Blender.empty())
  check((chunk as NoiseChunkExtender).`terrasect$getChunk`().`terrasect$getContext`() === local)
  return chunk
}
//?} else {
/*package terrasect.gametest

import net.minecraft.server.MinecraftServer

internal fun checkRegisteredHolderIdentity(server: MinecraftServer) = Unit
*///?}
