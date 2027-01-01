package terrasect.gametest

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState
import net.minecraft.core.Holder
import net.minecraft.server.MinecraftServer
import net.minecraft.world.level.biome.Biome
import net.minecraft.world.level.biome.Climate
import net.minecraft.world.level.biome.MultiNoiseBiomeSource
import net.minecraft.world.level.levelgen.DensityFunction
import org.apache.commons.lang3.function.FailableConsumer
import org.junit.jupiter.api.Assertions.assertTrue
import org.slf4j.LoggerFactory
import terrasect.compat.ResourceKeyCompat
import terrasect.definition.PresetRegistry
import terrasect.definition.RegionRegistry
import terrasect.extender.MultiNoiseBiomeSourceExtender
import terrasect.generation.DimensionContext

private val log = LoggerFactory.getLogger("ModdedBiomeConstraintGameTest")

private const val SEED = "terrasect-modded-biome-constraints"
private const val ALLOW_PRESET = "modded_biome_allow"
private const val BLOCK_PRESET = "modded_biome_block"
private const val BOP_NAMESPACE = "biomesoplenty"

private fun registerBiomePreset(id: String, configure: RegionRegistry.() -> Unit) {
  PresetRegistry.presets[id] =
    RegionRegistry().apply {
      setRoot("minecraft:overworld", "overworld_root")
      region("overworld_root")
      configure()
    }
}

private fun positionalExceptionProbe(
  source: MultiNoiseBiomeSource,
  sampler: Climate.Sampler,
  dimension: DimensionContext,
) {
  val parameters =
    (source as MultiNoiseBiomeSourceExtender)
      .`terrasect$getParameters`()
      .map({ it }, { it.value().parameters() })
  val positional =
    parameters.javaClass.getMethod(
      "findValuePositional",
      Climate.TargetPoint::class.java,
      Int::class.javaPrimitiveType,
      Int::class.javaPrimitiveType,
      Int::class.javaPrimitiveType,
    )
  @Suppress("UNCHECKED_CAST")
  fun raw(qx: Int, qz: Int): Holder<Biome> =
    positional.invoke(parameters, sampler.sample(qx, 0, qz), qx, 0, qz) as Holder<Biome>
  fun key(holder: Holder<Biome>) =
    holder.unwrapKey().map { ResourceKeyCompat.getKeyId(it) }.orElse("unknown")
  val coords =
    (-512..512 step 16)
      .asSequence()
      .flatMap { qx ->
        (-512..512 step 16).asSequence().map { qz -> qx to qz }
      }
      .firstOrNull { (qx, qz) ->
        val raw = raw(qx, qz)
        val region = dimension.traverser.traverse(qx shl 2, qz shl 2, dimension.cache).region
        !checkNotNull(dimension.biomeLookup).isAdmitted(region, raw.value())
      } ?: error("POSITIONAL_EXCEPTION_PROBE INVALID no rejected raw positional biome")
  val (qx, qz) = coords
  val before = raw(qx, qz)
  val regular = source.getNoiseBiome(qx, 0, qz, sampler)
  val region = dimension.traverser.traverse(qx shl 2, qz shl 2, dimension.cache).region
  val lookup = checkNotNull(dimension.biomeLookup)
  check(!lookup.isAdmitted(region, before.value()) && lookup.isAdmitted(region, regular.value())) {
    "POSITIONAL_EXCEPTION_PROBE INVALID normal filter control failed"
  }
  check(raw(qx, qz).value() === before.value()) {
    "POSITIONAL_EXCEPTION_PROBE INVALID pre-fault raw not stable"
  }
  val fault = IllegalStateException("positional-query-fault")
  val throwing =
    object : DensityFunction by sampler.temperature() {
      override fun compute(context: DensityFunction.FunctionContext): Double = throw fault
    }
  val faultSampler =
    Climate.Sampler(
      throwing,
      sampler.humidity(),
      sampler.continentalness(),
      sampler.erosion(),
      sampler.depth(),
      sampler.weirdness(),
      sampler.spawnTarget(),
    )
  val caught = runCatching { source.getNoiseBiome(qx, 0, qz, faultSampler) }.exceptionOrNull()
  check(caught === fault) {
    "POSITIONAL_EXCEPTION_PROBE INVALID injected sampler fault not propagated: $caught"
  }
  val after = raw(qx, qz)
  val second = raw(qx, qz)
  val same = after.value() === before.value()
  val secondSame = second.value() === before.value()
  val signature =
    "POSITIONAL_EXCEPTION_PROBE ${if (same && secondSame) "PASS" else "FAIL"} " +
      "q=($qx,0,$qz) faultIdentity=true rawBefore=${key(before)} regular=${key(regular)} " +
      "rawAfter=${key(after)} rawSecond=${key(second)} same=$same secondSame=$secondSame"
  log.info(signature)
  check(same && secondSame) { signature }

  fun withTemperature(temperature: DensityFunction) =
    Climate.Sampler(
      temperature,
      sampler.humidity(),
      sampler.continentalness(),
      sampler.erosion(),
      sampler.depth(),
      sampler.weirdness(),
      sampler.spawnTarget(),
    )
  val inactive = MultiNoiseBiomeSource.createFromList(parameters)
  check((inactive as MultiNoiseBiomeSourceExtender).`terrasect$getDimensionContext`() == null)
  val innerUnfiltered = inactive.getNoiseBiome(qx, 0, qz, sampler)
  check(innerUnfiltered.value() === before.value()) {
    "POSITIONAL_NESTED_PROBE INVALID inactive control"
  }
  var inner: Holder<Biome>? = null
  var calls = 0
  val reentrant =
    object : DensityFunction by sampler.temperature() {
      override fun compute(context: DensityFunction.FunctionContext): Double {
        if (calls++ == 0) inner = inactive.getNoiseBiome(qx, 0, qz, sampler)
        return sampler.temperature().compute(context)
      }
    }
  val outer = source.getNoiseBiome(qx, 0, qz, withTemperature(reentrant))
  val innerSame = checkNotNull(inner).value() === before.value()
  val outerSame = outer.value() === regular.value()
  val clean = raw(qx, qz).value() === before.value()
  val nestedSignature =
    "POSITIONAL_NESTED_PROBE ${if (innerSame && outerSame && clean) "PASS" else "FAIL"} " +
      "inner=${key(checkNotNull(inner))} outer=${key(outer)} calls=$calls innerSame=$innerSame outerSame=$outerSame clean=$clean"
  log.info(nestedSignature)
  check(calls == 1 && innerSame && outerSame && clean) { nestedSignature }
}

@Suppress("UnstableApiUsage")
private fun sampleBiomeConstraint(
  context: ClientGameTestContext,
  presetId: String,
  configure: RegionRegistry.() -> Unit,
): Set<String> {
  val originalPresetId = PresetRegistry.forcePresetId
  registerBiomePreset(presetId, configure)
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
    context.waitTicks(20)
    val sampled = LinkedHashSet<String>()
    game.server.runOnServer(
      FailableConsumer<MinecraftServer, Exception> { server ->
        val level = server.overworld()
        val dimensionId = ResourceKeyCompat.getKeyId(level.dimension())
        val dimensionContext =
          checkNotNull(DimensionContext.get(dimensionId)) {
            "no DimensionContext registered for $dimensionId with modded biome preset=$presetId"
          }
        val lookup =
          checkNotNull(dimensionContext.biomeLookup) {
            "no biome lookup compiled for modded biome preset=$presetId"
          }
        val biomeSource = level.chunkSource.generator.biomeSource
        val sampler = level.chunkSource.randomState().sampler()
        if (
          presetId == ALLOW_PRESET &&
            java.lang.Boolean.getBoolean("terrasect.positionalExceptionProbe")
        ) {
          positionalExceptionProbe(biomeSource as MultiNoiseBiomeSource, sampler, dimensionContext)
        }
        for (qx in -512..512 step 16) {
          for (qz in -512..512 step 16) {
            val holder = biomeSource.getNoiseBiome(qx, 0, qz, sampler)
            val id = holder.unwrapKey().map { ResourceKeyCompat.getKeyId(it) }.orElse("unknown")
            sampled += id
            val region =
              dimensionContext.traverser.traverse(qx shl 2, qz shl 2, dimensionContext.cache).region
            check(lookup.isAdmitted(region, holder.value())) {
              "source returned biome $id rejected by its region lookup at quart=($qx,$qz)"
            }
          }
        }
        log.info("modded biome preset={} types={}", presetId, sampled)
      }
    )
    return sampled
  } finally {
    closeCompatWorld(game)
    PresetRegistry.forcePresetId = originalPresetId
    PresetRegistry.presets.remove(presetId)
  }
}

@Suppress("UnstableApiUsage")
object ModdedBiomeConstraintGameTest : FabricClientGameTest {
  override fun runTest(context: ClientGameTestContext) {
    if (!GameTestFilter.shouldRun(this::class)) return

    val requiredMods = listOf("biomesoplenty", "terrablender")
    val modStatus = requiredMods.associateWith { FabricLoader.getInstance().isModLoaded(it) }
    assertTrue(
      modStatus.values.all { it },
      "modded biome constraint test requires Biomes O' Plenty and TerraBlender: " +
        modStatus.filterValues { !it }.keys,
    )

    val allowed =
      sampleBiomeConstraint(context, ALLOW_PRESET) {
        region("overworld_root").biomes { allowMods(BOP_NAMESPACE) }
      }
    assertTrue(
      allowed.isNotEmpty() && allowed.all { it.substringBefore(':') == BOP_NAMESPACE },
      "allowMods($BOP_NAMESPACE) returned non-BOP biomes: $allowed",
    )

    val blocked =
      sampleBiomeConstraint(context, BLOCK_PRESET) {
        region("overworld_root").biomes { blockMods(BOP_NAMESPACE) }
      }
    assertTrue(
      blocked.none { it.substringBefore(':') == BOP_NAMESPACE },
      "blockMods($BOP_NAMESPACE) returned a Biomes O' Plenty biome: $blocked",
    )
    log.info("modded biome constraint: allow={} block={}", allowed, blocked)
  }
}
