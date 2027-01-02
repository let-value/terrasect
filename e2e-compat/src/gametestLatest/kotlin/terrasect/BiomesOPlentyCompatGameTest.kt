package terrasect.gametest

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState
import net.minecraft.server.MinecraftServer
import net.minecraft.world.level.biome.Climate
import net.minecraft.world.level.biome.MultiNoiseBiomeSource
import org.apache.commons.lang3.function.FailableConsumer
import org.junit.jupiter.api.Assertions.assertTrue
import org.slf4j.LoggerFactory
import terrasect.definition.PresetRegistry
import terrasect.definition.RegionRegistry
import terrasect.extender.MultiNoiseBiomeSourceExtender

private val log = LoggerFactory.getLogger("BiomesOPlentyCompatGameTest")

private const val SEED = "terrasect-bop-compat"
private const val COMPAT_PRESET = "bop_compat_climate_constrained"

// Same climate window the smoke preset uses to force the noise/climate pipeline to actually
// reshape terrain, rather than passing through untouched vanilla generation.
private fun registerCompatPreset() {
  PresetRegistry.presets[COMPAT_PRESET] =
    RegionRegistry().apply {
      setRoot("minecraft:overworld", "overworld_root")
      region("overworld_root").climate {
        temperature(-200, 400)
        humidity(0, 800)
        precipitation("rain")
      }
    }
}

// Biomes O' Plenty's unique surface area, from Terrasect's perspective, is the ~70 overworld
// biomes it registers via TerraBlender. The real compat risk isn't "does BOP load" (covered by
// CompatSmokeGameTest) — it's whether Terrasect's own climate-constraint mixins, which reshape
// the same temperature/humidity/continentalness inputs TerraBlender's regions are keyed on, end
// up starving BOP's regions out of the generated world entirely.
// Evidence: a biomesoplenty-namespaced biome is actually reachable via the real biome source
// under a Terrasect climate constraint, sampled without materializing chunks.
@Suppress("UnstableApiUsage")
object BiomesOPlentyCompatGameTest : FabricClientGameTest {
  override fun runTest(context: ClientGameTestContext) {
    if (!GameTestFilter.shouldRun(this::class)) return

    val originalPresetId = PresetRegistry.forcePresetId
    registerCompatPreset()
    PresetRegistry.forcePresetId = COMPAT_PRESET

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

      var found: String? = null
      var sampled = 0
      game.server.runOnServer(
        FailableConsumer<MinecraftServer, Exception> { server ->
          val result = sampleBiomes(server)
          found = result.first
          sampled = result.second
        }
      )

      assertTrue(
        found != null,
        "no biomesoplenty-namespaced biome found within +/-2048 blocks of spawn under a Terrasect " +
          "climate constraint (sampled $sampled points) — TerraBlender's region injection may be " +
          "getting starved out by Terrasect's climate-constraint pipeline",
      )
      log.info("bop compat: OK — found {}", found)
    } finally {
      closeCompatWorld(game)
      PresetRegistry.forcePresetId = originalPresetId
      PresetRegistry.presets.remove(COMPAT_PRESET)
    }
  }

  private fun sampleBiomes(server: MinecraftServer): Pair<String?, Int> {
    val level = server.overworld()
    val source = level.chunkSource.generator.biomeSource as MultiNoiseBiomeSource
    val extender = source as MultiNoiseBiomeSourceExtender
    val context = checkNotNull(extender.`terrasect$getDimensionContext`())
    check(context.biomeLookup == null && context.noiseRegistry == null)
    val parameters = extender.`terrasect$getParameters`().map({ it }, { it.value().parameters() })
    val positional =
      parameters.javaClass.getMethod(
        "findValuePositional",
        Climate.TargetPoint::class.java,
        Int::class.javaPrimitiveType,
        Int::class.javaPrimitiveType,
        Int::class.javaPrimitiveType,
      )
    val sampler = level.chunkSource.randomState().sampler()
    var found: String? = null
    var sampled = 0
    var witnessed = false
    val points = (-512..512 step 16).flatMap { x -> (-512..512 step 16).map { z -> x to z } }
    for ((qx, qz) in points) {
      sampled++
      val raw = if (witnessed) null else sampler.sample(qx, 0, qz)
      val holder = source.getNoiseBiome(qx, 0, qz, sampler)
      val id = holder.unwrapKey().orElseThrow().identifier()
      if (id.namespace == "biomesoplenty") found = id.toString()
      if (raw != null) {
        val target =
          Climate.TargetPoint(
            raw.temperature().coerceIn(-200, 400),
            raw.humidity().coerceIn(0, 800),
            raw.continentalness(),
            raw.erosion(),
            raw.depth(),
            raw.weirdness(),
          )
        val rawBiome = positional.invoke(parameters, raw, qx, 0, qz)
        val expected = positional.invoke(parameters, target, qx, 0, qz)
        if (rawBiome != expected && positional.invoke(parameters, raw, qx, 0, qz) == rawBiome) {
          val actual = source.getNoiseBiome(qx, 0, qz, sampler)
          log.info(
            "bop positional witness ({},{}): raw={} expected={} actual={}",
            qx,
            qz,
            rawBiome,
            expected,
            actual,
          )
          check(raw == sampler.sample(qx, 0, qz)) { "raw climate sampler changed" }
          check(actual == expected) { "positional biome did not use the clamped climate" }
          witnessed = true
        }
      }
      if (found != null && witnessed) break
    }
    check(witnessed) { "inconclusive: no native TerraBlender biome differs under the clamp" }
    log.info("bop compat: sampled={} biomesoplenty biome found={}", sampled, found ?: "none")
    return found to sampled
  }
}
