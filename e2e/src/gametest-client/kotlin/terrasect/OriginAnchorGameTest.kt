//? if latest {
package terrasect.gametest

import kotlin.math.abs
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState
import net.minecraft.commands.CommandSource
import net.minecraft.core.BlockPos
import net.minecraft.network.chat.Component
import net.minecraft.server.MinecraftServer
import net.minecraft.world.phys.Vec3
import org.apache.commons.lang3.function.FailableConsumer
import org.junit.jupiter.api.Assertions.assertAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.function.Executable
import org.slf4j.LoggerFactory
import terrasect.definition.PresetRegistry
import terrasect.definition.RegionRegistry
import terrasect.definition.Strategy
import terrasect.generation.DimensionContext

private val log = LoggerFactory.getLogger("OriginAnchorGameTest")

private const val SEED = "origin-anchor"
private const val OFF_PRESET = "origin_anchor_off"
private const val ON_PRESET = "origin_anchor_on"
private const val TARGET = "target"

private data class CommandComparison(
  val raw: Vec3,
  val command: String,
  val floor: String,
  val truncated: String,
  val fractional: String,
)

// The anchored region's reported center is exactly the origin in principle; allow a chunk of slack
// so the assertion documents intent ("near zero") rather than pinning an exact value.
private const val NEAR_ZERO = 16

// Without the anchor the same region's canonical center falls somewhere on the scattered plane. For
// this seed it lands well outside the near-zero window; requiring a clear gap proves the anchor is
// what moved it, not that every run happens to sit near origin.
private const val CLEARLY_AWAY = 256

private fun preset(anchor: Boolean): RegionRegistry =
  RegionRegistry().apply {
    setRoot("minecraft:overworld", "root")
    region("root").radius(2000).strategy(Strategy.voronoi())
    region(TARGET).parent("root").radius(500).apply { if (anchor) originAnchor() }
    region("filler").parent("root").radius(500)
  }

// Two-run origin-anchor test. Both runs use the same two-region preset and locate the same region
// (`.target`); they differ only in whether that region is marked `originAnchor`.
//   Run 1 (no anchor): the region's center lands wherever the seed puts it — we don't care where.
//   Run 2 (anchored):  loading the world shifts every coordinate so the region's center sits at
//                      world (0, 0), so locating the same region now reports a near-zero center.
@Suppress("UnstableApiUsage")
object OriginAnchorGameTest : FabricClientGameTest {
  override fun runTest(context: ClientGameTestContext) {
    if (GameTestFilter.shouldRun(SmokeGameTest::class)) {
      runForcedAnchorAudit(context, SEED, TARGET, ::preset)
    }
    if (!GameTestFilter.shouldRun(this::class)) return

    PresetRegistry.presets[OFF_PRESET] = preset(anchor = false)
    PresetRegistry.presets[ON_PRESET] = preset(anchor = true)
    try {
      val comparisons = mutableListOf<CommandComparison>()
      val unanchored = locateTargetCenter(context, OFF_PRESET, comparisons)
      val anchored = locateTargetCenter(context, ON_PRESET)

      log.info("unanchored .{} center = {}", TARGET, unanchored)
      log.info("anchored   .{} center = {}", TARGET, anchored)

      assertTrue(
        abs(anchored.first) <= NEAR_ZERO && abs(anchored.second) <= NEAR_ZERO,
        "anchored .$TARGET center should sit near world origin, was $anchored",
      )
      assertTrue(
        abs(unanchored.first) >= CLEARLY_AWAY || abs(unanchored.second) >= CLEARLY_AWAY,
        "unanchored .$TARGET center should be clearly away from origin (else the anchor proved " +
          "nothing), was $unanchored",
      )
      assertEquals(6, comparisons.size, "both axes, all three commands")
      assertAll(
        comparisons.map { row ->
          Executable {
            assertNotEquals(
              row.floor,
              row.truncated,
              "inconclusive controls: ${row.command} at ${row.raw}",
            )
            assertEquals(
              row.floor,
              row.fractional,
              "${row.command} must use the containing block at ${row.raw}",
            )
          }
        }
      )
    } finally {
      PresetRegistry.forcePresetId = null
      PresetRegistry.presets.remove(OFF_PRESET)
      PresetRegistry.presets.remove(ON_PRESET)
    }
  }

  // Loads a world under the given preset and asks the live DimensionContext to locate the target
  // region, returning its reported center. Locating by name (no player context) hits the same
  // canonical resolution the anchor itself is derived from, so an active anchor drives the result
  // to origin.
  private fun locateTargetCenter(
    context: ClientGameTestContext,
    presetId: String,
    comparisons: MutableList<CommandComparison>? = null,
  ): Pair<Int, Int> {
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

      var center = 0 to 0
      game.server.runOnServer(
        FailableConsumer<MinecraftServer, Exception> { server ->
          val ctx = DimensionContext.get("minecraft:overworld")
          assertNotNull(ctx, "[$presetId] DimensionContext must be active for the forced preset")
          val located = ctx!!.locator.query(".$TARGET")
          assertNotNull(located, "[$presetId] must locate .$TARGET")
          center = located!!.centerX to located.centerZ
          if (comparisons != null) comparisons += compareCommands(server, ctx)
        }
      )
      return center
    } finally {
      game.close()
    }
  }

  private fun compareCommands(
    server: MinecraftServer,
    ctx: DimensionContext,
  ): List<CommandComparison> {
    check(
      ctx.seed == 5528638635671147062L && ctx.traverser.offsetX == 0 && ctx.traverser.offsetZ == 0
    )
    val messages = mutableListOf<String>()
    val output =
      object : CommandSource {
        override fun sendSystemMessage(message: Component) {
          messages += message.string
        }

        override fun acceptsSuccess() = true

        override fun acceptsFailure() = true

        override fun shouldInformAdmins() = false
      }
    val source = server.createCommandSourceStack().withSource(output)
    val dispatcher = server.commands.dispatcher
    fun execute(command: String, position: Vec3): String {
      messages.clear()
      check(dispatcher.execute(command, source.withPosition(position)) == 1)
      return messages.single()
    }
    return listOf(Vec3(-489.25, 64.0, 0.0), Vec3(0.0, 64.0, -356.25)).flatMap { raw ->
      val floor = BlockPos.containing(raw)
      val truncated = Vec3(raw.x.toInt().toDouble(), raw.y, raw.z.toInt().toDouble())
      val floorOwner = ctx.traverser.traverse(floor.x, floor.z, ctx.cache).region.name
      val truncOwner =
        ctx.traverser.traverse(truncated.x.toInt(), truncated.z.toInt(), ctx.cache).region.name
      check(floorOwner == "filler" && truncOwner == TARGET) {
        "inconclusive region controls at $raw"
      }
      val floorPosition = Vec3(floor.x.toDouble(), raw.y, floor.z.toDouble())
      listOf("ts query", "ts locate .$TARGET", "ts print").map { command ->
        CommandComparison(
            raw,
            command,
            execute(command, floorPosition),
            execute(command, truncated),
            execute(command, raw),
          )
          .also {
            log.info(
              "command coordinate: {} at {} floor={} truncated={} fractional={}",
              command,
              raw,
              it.floor,
              it.truncated,
              it.fractional,
            )
          }
      }
    }
  }
}
//?}
