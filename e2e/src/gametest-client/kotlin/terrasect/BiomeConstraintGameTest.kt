//? if latest {
package terrasect.gametest

import java.nio.file.Path
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext
import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState
import net.minecraft.core.BlockPos
import net.minecraft.server.MinecraftServer
import org.apache.commons.lang3.function.FailableConsumer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.slf4j.LoggerFactory
import terrasect.compat.ResourceKeyCompat
import terrasect.definition.PresetRegistry
import terrasect.definition.RegionRegistry
import terrasect.instrumentation.InMemoryBackend
import terrasect.instrumentation.Instr
import terrasect.instrumentation.MetricsBackend
import terrasect.instrumentation.MetricsConfig
import terrasect.instrumentation.TerrasectInstrScope
import terrasect.instrumentation.TerrasectMetricEvent

private val log = LoggerFactory.getLogger("BiomeConstraintGameTest")

private const val SEED = "biome-constraints"
private const val DISABLED_PRESET = "__disabled__"
private const val BLOCK_BIOME_PRESET = "biome_constraint_block_observed_biome"
private const val SETTLE_TICKS = 40

private val SCAN_RADIUS = 128
private val SAMPLE_STEP = 4
private val BIOME_ID = Regex("[a-z0-9_.-]+:[a-z0-9/._-]+")
private val EXPECTED_SAMPLE_COUNT =
  (SCAN_RADIUS * 2 / SAMPLE_STEP + 1) * (SCAN_RADIUS * 2 / SAMPLE_STEP + 1)

private val SCREENSHOTS_BASE: Path by lazy {
  e2eScreenshotsBase(object {}.javaClass)
}

private fun registerBlockBiomePreset(biomeId: String) {
  require(BIOME_ID.matches(biomeId)) {
    "Invalid biome resource ID selected from vanilla sample: $biomeId"
  }
  PresetRegistry.presets[BLOCK_BIOME_PRESET] =
    RegionRegistry().apply {
      setRoot("minecraft:overworld", "overworld_root")
      region("overworld_root").biomes { blockNames(biomeId) }
    }
}

private fun configureOverheadBiomeCamera(client: Minecraft) {
  client.player?.let { player ->
    player.xRot = 90f
    player.yRot = 0f
    player.abilities.mayfly = true
    player.abilities.flying = true
    player.onUpdateAbilities()
  }
}

private fun enableBiomeInstrumentation(): MetricsBackend {
  MetricsConfig.enabled = true
  MetricsConfig.countersEnabled = true
  MetricsConfig.clearScopeOverrides()
  for (scope in TerrasectInstrScope.entries) {
    if (scope != TerrasectInstrScope.BIOME) MetricsConfig.setScopeEnabled(scope, false)
  }
  for (event in TerrasectMetricEvent.entries) {
    if (event != TerrasectMetricEvent.BIOME_APPLIED &&
      event != TerrasectMetricEvent.BIOME_REJECTED &&
      event != TerrasectMetricEvent.BIOME_FALLBACK_APPLIED &&
      event != TerrasectMetricEvent.BIOME_REJECTED_NO_FALLBACK
    ) {
      MetricsConfig.setEventCountersEnabled(event, false)
    }
  }
  val previous = Instr.getBackend()
  Instr.setBackend(InMemoryBackend())
  return previous
}

private fun restoreBiomeInstrumentation(previous: MetricsBackend) {
  MetricsConfig.enabled = false
  MetricsConfig.countersEnabled = false
  MetricsConfig.clearScopeOverrides()
  Instr.setBackend(previous)
}

@Suppress("UnstableApiUsage")
private fun runBiomeProbe(
  context: ClientGameTestContext,
  presetId: String?,
  scenarioName: String,
  screenshotLabel: String?,
  screenshotDir: Path?,
): Map<String, Int> {
  val originalPresetId = PresetRegistry.forcePresetId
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
    game.server.runOnServer(
      FailableConsumer<MinecraftServer, Exception> { server ->
        server.playerList.players[0].teleportTo(8.0, 120.0, 8.0)
      }
    )
    context.waitTicks(SETTLE_TICKS)

    context.runOnClient(
      FailableConsumer<Minecraft, Exception> { client -> configureOverheadBiomeCamera(client) }
    )
    context.waitTicks(10)
    game.clientLevel.waitForChunksRender()

    if (screenshotLabel != null && screenshotDir != null) {
      context.runOnClient(
        FailableConsumer<Minecraft, Exception> { client -> configureOverheadBiomeCamera(client) }
      )
      context.waitTicks(5)
      context.takeScreenshot(
        TestScreenshotOptions.of(screenshotLabel).withDestinationDir(screenshotDir)
      )
      log.info("[{}] screenshot -> {}/{}.png", scenarioName, screenshotDir, screenshotLabel)
    }

    val biomeCounts = LinkedHashMap<String, Int>()
    game.server.runOnServer(
      FailableConsumer<MinecraftServer, Exception> { server ->
        val level = server.overworld()
        for (bx in -SCAN_RADIUS..SCAN_RADIUS step SAMPLE_STEP) {
          for (bz in -SCAN_RADIUS..SCAN_RADIUS step SAMPLE_STEP) {
            val biome =
              level
                .getBiome(BlockPos(bx, 64, bz))
                .unwrapKey()
                .map { ResourceKeyCompat.getKeyId(it) }
                .orElseThrow { IllegalStateException("Unkeyed biome at ($bx, 64, $bz)") }
            require(BIOME_ID.matches(biome)) { "Invalid biome ID $biome at ($bx, 64, $bz)" }
            biomeCounts[biome] = (biomeCounts[biome] ?: 0) + 1
          }
        }
        val top5 =
          biomeCounts.entries
            .sortedByDescending { it.value }
            .take(5)
            .joinToString { "${it.key.substringAfterLast(':')}×${it.value}" }
        log.info(
          "[{}] preset={} biomes: total={} types=[{}]",
          scenarioName,
          presetId,
          biomeCounts.values.sum(),
          top5.ifEmpty { "none" },
        )
      }
    )

    return biomeCounts
  } finally {
    game.close()
    PresetRegistry.forcePresetId = originalPresetId
  }
}

private fun biomeEventCount(event: TerrasectMetricEvent): Long =
  Instr.counterSnapshot()
    .filter {
      it.id.scope == TerrasectInstrScope.BIOME.id && it.id.event == event.id
    }
    .sumOf { it.value }

// The blocked name is selected deterministically from the vanilla sample so the positive control
// proves that the exact same coordinate grid contains a biome the constraint can reject.
@Suppress("UnstableApiUsage")
object BiomeConstraintBlockByNameGameTest : FabricClientGameTest {
  override fun runTest(context: ClientGameTestContext) {
    if (!GameTestFilter.shouldRun(this::class)) return

    val screenshotDir = SCREENSHOTS_BASE.resolve("BiomeConstraintBlockByNameTest")
    val previousBackend = enableBiomeInstrumentation()
    val previousPresetId = PresetRegistry.forcePresetId
    val previousPreset = PresetRegistry.presets[BLOCK_BIOME_PRESET]

    try {
      val vanillaCounts =
        runBiomeProbe(
          context,
          DISABLED_PRESET,
          "vanilla",
          "vanilla_biomes",
          screenshotDir.resolve("vanilla"),
        )

      assertEquals(
        EXPECTED_SAMPLE_COUNT,
        vanillaCounts.values.sum(),
        "[block_by_name] vanilla probe must complete the full matched coordinate grid.",
      )
      val blockedBiomeId =
        vanillaCounts.entries
          .filter { it.value > 0 }
          .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
          .firstOrNull()
          ?.key
          ?: error("[block_by_name] vanilla probe found no named biome: $vanillaCounts")
      val vanillaBlockedBiome = vanillaCounts.getValue(blockedBiomeId)
      assertTrue(
        vanillaBlockedBiome > 0,
        "[block_by_name] positive control must contain $blockedBiomeId at matched sample coordinates.",
      )

      Instr.reset()
      registerBlockBiomePreset(blockedBiomeId)
      val constrainedCounts =
        runBiomeProbe(
          context,
          BLOCK_BIOME_PRESET,
          "block_biome_" + blockedBiomeId.substringAfter(':').replace('/', '_'),
          "blocked_biome",
          screenshotDir.resolve("blocked"),
        )

      assertEquals(
        EXPECTED_SAMPLE_COUNT,
        constrainedCounts.values.sum(),
        "[block_by_name] constrained probe must complete the full matched coordinate grid.",
      )

      val appliedCount = biomeEventCount(TerrasectMetricEvent.BIOME_APPLIED)
      val rejectedCount = biomeEventCount(TerrasectMetricEvent.BIOME_REJECTED)
      val fallbackCount = biomeEventCount(TerrasectMetricEvent.BIOME_FALLBACK_APPLIED)
      val constrainedBlockedBiome = constrainedCounts[blockedBiomeId] ?: 0

      log.info(
        "[block_by_name] summary: blocked_biome={} vanilla_count={} constrained_count={} " +
          "BIOME_APPLIED={} BIOME_REJECTED={} BIOME_FALLBACK={}",
        blockedBiomeId,
        vanillaBlockedBiome,
        constrainedBlockedBiome,
        appliedCount,
        rejectedCount,
        fallbackCount,
      )

      assertEquals(
        0,
        constrainedBlockedBiome,
        "[block_by_name] blockNames($blockedBiomeId) must produce zero matching biomes in the " +
          "matched sampled area; found $constrainedBlockedBiome (rejected=$rejectedCount, " +
          "fallback=$fallbackCount). Other biomes in constrained world: $constrainedCounts.",
      )
      assertTrue(
        appliedCount > 0,
        "[block_by_name] BIOME_APPLIED counter must be > 0 — the biome admission read path was " +
          "exercised in the constrained world (got $appliedCount). Vanilla biomes: $vanillaCounts.",
      )
      assertTrue(
        rejectedCount > 0 && fallbackCount > 0,
        "[block_by_name] blocking $blockedBiomeId must reject and replace sampled selections " +
          "(rejected=$rejectedCount, fallback=$fallbackCount).",
      )
    } finally {
      PresetRegistry.forcePresetId = previousPresetId
      if (previousPreset == null) {
        PresetRegistry.presets.remove(BLOCK_BIOME_PRESET)
      } else {
        PresetRegistry.presets[BLOCK_BIOME_PRESET] = previousPreset
      }
      restoreBiomeInstrumentation(previousBackend)
    }
  }
}
//?}
