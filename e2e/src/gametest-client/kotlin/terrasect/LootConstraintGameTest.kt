package terrasect.gametest

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.Registries
import net.minecraft.server.MinecraftServer
import net.minecraft.world.entity.EntitySpawnReason
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.level.storage.loot.BuiltInLootTables
import net.minecraft.world.level.storage.loot.LootParams
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSets
import net.minecraft.world.level.storage.loot.parameters.LootContextParams
import net.minecraft.world.phys.Vec3
import org.apache.commons.lang3.function.FailableConsumer
import org.junit.jupiter.api.Assertions.assertAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.slf4j.LoggerFactory
import terrasect.compat.ResourceKeyCompat
import terrasect.definition.PresetRegistry
import terrasect.definition.RegionRegistry
import terrasect.definition.Strategy
import terrasect.extender.ChunkAccessExtender
import terrasect.generation.DimensionContext
import terrasect.instrumentation.InMemoryBackend
import terrasect.instrumentation.Instr
import terrasect.instrumentation.MetricsBackend
import terrasect.instrumentation.MetricsConfig
import terrasect.instrumentation.TerrasectInstrScope
import terrasect.instrumentation.TerrasectMetricEvent

private val log = LoggerFactory.getLogger("LootConstraintGameTest")

private const val SEED = "loot-constraints"
private const val DISABLED_PRESET = "__disabled__"
private const val BLOCK_ALL_PRESET = "loot_constraint_block_all"
private const val ROLL_COUNT = 200

private fun registerBlockAllPreset() {
  PresetRegistry.presets[BLOCK_ALL_PRESET] =
    RegionRegistry().apply {
      setRoot("minecraft:overworld", "overworld_root")
      region("overworld_root").strategy(Strategy.subdivision().tiling())
      region("blocked").parent("overworld_root").budget(128).loot { blockMods("minecraft") }
      region("open").parent("overworld_root").budget(128)
    }
}

private fun enableLootInstrumentation(): MetricsBackend {
  MetricsConfig.enabled = true
  MetricsConfig.countersEnabled = true
  MetricsConfig.clearScopeOverrides()
  for (scope in TerrasectInstrScope.entries) {
    if (scope != TerrasectInstrScope.LOOT) MetricsConfig.setScopeEnabled(scope, false)
  }
  for (event in TerrasectMetricEvent.entries) {
    if (event != TerrasectMetricEvent.LOOT_APPLIED)
      MetricsConfig.setEventCountersEnabled(event, false)
  }
  val previous = Instr.getBackend()
  Instr.setBackend(InMemoryBackend())
  return previous
}

private fun restoreLootInstrumentation(previous: MetricsBackend) {
  MetricsConfig.enabled = false
  MetricsConfig.countersEnabled = false
  MetricsConfig.clearScopeOverrides()
  Instr.setBackend(previous)
}

private fun lootAppliedCount(): Long =
  Instr.counterSnapshot()
    .filter {
      it.id.scope == TerrasectInstrScope.LOOT.id &&
        it.id.event == TerrasectMetricEvent.LOOT_APPLIED.id
    }
    .sumOf { it.value }

private data class LootRolls(
  val dungeonItems: Int,
  val dungeonApplied: Long,
  val deathItems: Int,
  val deathApplied: Long,
  val trialItems: Int,
  val trialApplied: Long,
  val fractional: List<FractionalRoll>,
)

private data class FractionalRoll(
  val x: Double,
  val allowed: Boolean,
  val items: Int,
  val beef: Int,
  val applied: Long,
)

private fun checkLootRegion(
  server: MinecraftServer,
  presetId: String?,
  pos: Vec3,
  allowed: Boolean,
) {
  val dimension = DimensionContext.get("minecraft:overworld")
  if (presetId != BLOCK_ALL_PRESET) {
    check(dimension == null)
    return
  }
  val active = checkNotNull(dimension)
  val lookup = checkNotNull(active.lootLookup)
  val block = BlockPos.containing(pos)
  val region = active.traverser.traverse(block.x, block.z, active.cache).region
  val chunk = server.overworld().getChunk(block.x shr 4, block.z shr 4) as ChunkAccessExtender
  val cached = chunk.`terrasect$getContext`()?.getRegion(block.x, block.z)
  check(cached == null || cached === region)
  check(region.name == if (allowed) "open" else "blocked")
  check(lookup.allowDrop(region, Items.BEEF) == allowed)
  if (pos.x != pos.x.toInt().toDouble()) {
    val truncated = active.traverser.traverse(pos.x.toInt(), block.z, active.cache).region
    check(lookup.allowDrop(truncated, Items.BEEF) != allowed)
    log.info(
      "fractional origin={} floor={} owner={} trunc={} owner={} cached={}",
      pos.x,
      block.x,
      region.name,
      pos.x.toInt(),
      truncated.name,
      cached != null,
    )
  }
}

private fun rollCowDeathLoot(
  server: MinecraftServer,
  presetId: String?,
  x: Double = 8.0,
  allowed: Boolean = false,
): List<ItemStack> {
  val level = server.overworld()
  val cowType =
    server
      .registryAccess()
      .lookupOrThrow(Registries.ENTITY_TYPE)
      .listElements()
      .filter { ResourceKeyCompat.getKeyId(it.key()) == "minecraft:cow" }
      .findFirst()
      .orElseThrow()
      .value()
  val cow = checkNotNull(cowType.create(level, EntitySpawnReason.COMMAND)) as LivingEntity
  cow.setPos(x, 60.0, 8.0)
  checkLootRegion(server, presetId, cow.position(), allowed)
  val table = cow.getLootTable().orElseThrow()
  check(ResourceKeyCompat.getKeyId(table) == "minecraft:entities/cow")
  val items = mutableListOf<ItemStack>()
  // Use the ordinary death-loot overload and collect its consumer output without spawning a mob.
  cow.dropFromLootTable(level, cow.damageSources().generic(), false, table) { items += it }
  return items
}

private fun rollWorldLoot(server: MinecraftServer, presetId: String?): LootRolls {
  val level = server.overworld()
  val lootTable = server.reloadableRegistries().getLootTable(BuiltInLootTables.SIMPLE_DUNGEON)
  val params =
    LootParams.Builder(level)
      .withParameter(LootContextParams.ORIGIN, Vec3(8.0, 60.0, 8.0))
      .create(LootContextParamSets.CHEST)
  val beforeDungeon = lootAppliedCount()
  var dungeonItems = 0
  for (i in 0 until ROLL_COUNT) {
    val items = lootTable.getRandomItems(params, SEED.hashCode().toLong() + i)
    dungeonItems += items.sumOf { it.count }
  }
  val beforeDeath = lootAppliedCount()
  val deathItems = rollCowDeathLoot(server, presetId).sumOf { it.count }
  val beforeTrial = lootAppliedCount()
  var trialItems = 0
  val trial = server.reloadableRegistries().getLootTable(BuiltInLootTables.TRIAL_CHAMBERS_REWARD)
  // The reward table reaches nested raw tables through the unseeded Params consumer overload.
  trial.getRandomItems(params) { trialItems += it.count }
  val trialApplied = lootAppliedCount() - beforeTrial
  val fractional =
    listOf(-0.25 to true, -7.5 to false).map { (x, allowed) ->
      val before = lootAppliedCount()
      val items = rollCowDeathLoot(server, presetId, x, allowed)
      FractionalRoll(
          x,
          allowed,
          items.sumOf { it.count },
          items.filter { it.item === Items.BEEF }.sumOf { it.count },
          lootAppliedCount() - before,
        )
        .also { log.info("preset={} fractional {}", presetId, it) }
    }
  return LootRolls(
    dungeonItems,
    beforeDeath - beforeDungeon,
    deathItems,
    beforeTrial - beforeDeath,
    trialItems,
    trialApplied,
    fractional,
  )
}

@Suppress("UnstableApiUsage")
private fun rollLoot(
  context: ClientGameTestContext,
  presetId: String?,
  scenarioName: String,
): LootRolls {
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
    lateinit var rolls: LootRolls
    game.server.runOnServer(
      FailableConsumer<MinecraftServer, Exception> { server ->
        rolls = rollWorldLoot(server, presetId)
      }
    )
    log.info(
      "[{}] preset={} dungeonItems={} over {} rolls dungeonApplied={} cowDeathItems={} deathApplied={} " +
        "trialItems={} trialApplied={}",
      scenarioName,
      presetId,
      rolls.dungeonItems,
      ROLL_COUNT,
      rolls.dungeonApplied,
      rolls.deathItems,
      rolls.deathApplied,
      rolls.trialItems,
      rolls.trialApplied,
    )
    return rolls
  } finally {
    game.close()
    PresetRegistry.forcePresetId = originalPresetId
  }
}

private fun assertFractionalLoot(vanilla: LootRolls, constrained: LootRolls) {
  assertAll(
    {
      assertTrue(
        vanilla.fractional.all { it.beef > 0 && it.applied == 0L },
        "vanilla fractional loot",
      )
    },
    {
      val open = constrained.fractional.single { it.allowed }
      assertTrue(open.beef > 0, "open region at ${open.x} must emit beef: $open")
      assertEquals(0L, open.applied, "open region must not apply a loot constraint")
    },
    {
      val blocked = constrained.fractional.single { !it.allowed }
      assertEquals(0, blocked.items, "blocked region at ${blocked.x} must suppress loot: $blocked")
      assertEquals(1L, blocked.applied, "blocked region must apply one loot constraint")
    },
  )
}

// Vanilla baseline vs. blockMods("minecraft") on Region.loot: proves per-region loot filtering
// works on the real LootTable.getRandomItems path, using the exact same Region/SelectionConstraints
// machinery as mob spawning and structure selection (position -> Region via chunk/traverse lookup,
// then name/tag/mod allow-block evaluation) rather than a bespoke mechanism.
// Vanilla rolls produce items; constrained rolls emit none and count each top-level roll once.
@Suppress("UnstableApiUsage")
object LootConstraintBlockAllGameTest : FabricClientGameTest {
  override fun runTest(context: ClientGameTestContext) {
    if (!GameTestFilter.shouldRun(this::class)) return

    val previousBackend = enableLootInstrumentation()

    try {
      val vanilla = rollLoot(context, DISABLED_PRESET, "vanilla")

      Instr.reset()
      registerBlockAllPreset()
      val constrained = rollLoot(context, BLOCK_ALL_PRESET, "block_all")
      val vanillaItems = vanilla.dungeonItems
      val constrainedItems = constrained.dungeonItems
      val appliedCount = constrained.dungeonApplied

      log.info(
        "[block_all] summary: vanilla_items={} constrained_items={} LOOT_APPLIED={}",
        vanillaItems,
        constrainedItems,
        appliedCount,
      )

      assertTrue(
        vanillaItems > 0,
        "[block_all] vanilla simple_dungeon rolls must produce items to prove the loot table " +
          "isn't empty by construction (got $vanillaItems over $ROLL_COUNT rolls).",
      )
      assertEquals(ROLL_COUNT.toLong(), appliedCount, "one application per dungeon roll")
      assertEquals(
        0,
        constrainedItems,
        "[block_all] blockMods(minecraft) on Region.loot must suppress every vanilla-namespaced " +
          "loot item; found $constrainedItems item(s) across $ROLL_COUNT rolls.",
      )
      assertTrue(vanilla.deathItems > 0, "vanilla cow death loot must produce items")
      assertAll(
        {
          assertEquals(
            0,
            constrained.deathItems,
            "block-all must suppress cow death consumer output",
          )
        },
        { assertEquals(1L, constrained.deathApplied, "one application per cow death roll") },
        { assertTrue(vanilla.trialItems > 0, "vanilla nested trial reward must produce items") },
        { assertEquals(0, constrained.trialItems, "nested reward must emit no items") },
        { assertEquals(1L, constrained.trialApplied, "one application per nested reward") },
        { assertEquals(0L, vanilla.dungeonApplied + vanilla.deathApplied + vanilla.trialApplied) },
      )
      assertFractionalLoot(vanilla, constrained)
      log.info("loot constraints: OK — vanilla loot was suppressed")
    } finally {
      PresetRegistry.forcePresetId = null
      PresetRegistry.presets.remove(BLOCK_ALL_PRESET)
      restoreLootInstrumentation(previousBackend)
    }
  }
}
