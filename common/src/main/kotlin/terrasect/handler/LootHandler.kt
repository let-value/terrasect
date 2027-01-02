package terrasect.handler

import java.util.function.Consumer
import java.util.function.Predicate
import net.minecraft.core.BlockPos
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.storage.loot.LootContext
import net.minecraft.world.level.storage.loot.LootParams
import net.minecraft.world.phys.Vec3
import terrasect.compat.LootContextCompat
import terrasect.compat.ResourceKeyCompat
import terrasect.extender.ChunkAccessExtender
import terrasect.generation.DimensionContext
import terrasect.instrumentation.TerrasectInstr
import terrasect.instrumentation.TerrasectMetricEvent

private val instr = TerrasectInstr.loot

object LootHandler {
  @JvmStatic
  fun filterConsumer(context: LootContext, output: Consumer<ItemStack>): Consumer<ItemStack> =
    filterConsumer(blockedDrops(context.level, LootContextCompat.getOrigin(context)), output)

  @JvmStatic
  fun filterConsumer(params: LootParams, output: Consumer<ItemStack>): Consumer<ItemStack> =
    filterConsumer(blockedDrops(params.level, LootContextCompat.getOrigin(params)), output)

  @JvmStatic
  fun filterDrops(context: LootContext, drops: MutableList<ItemStack>) {
    val blocked = blockedDrops(context.level, LootContextCompat.getOrigin(context)) ?: return
    drops.removeIf(blocked)
  }

  private fun filterConsumer(
    blocked: Predicate<ItemStack>?,
    output: Consumer<ItemStack>,
  ): Consumer<ItemStack> =
    if (blocked == null) output
    else Consumer { stack -> if (!blocked.test(stack)) output.accept(stack) }

  private fun blockedDrops(level: ServerLevel, origin: Vec3?): Predicate<ItemStack>? {
    if (origin == null) return null
    val dimId = ResourceKeyCompat.getKeyId(level.dimension())
    val ctx = DimensionContext.get(dimId) ?: return null
    val lookup = ctx.lootLookup ?: return null
    val block = BlockPos.containing(origin)
    val blockX = block.x
    val blockZ = block.z
    val chunk = level.getChunk(blockX shr 4, blockZ shr 4)
    val region =
      (chunk as? ChunkAccessExtender)?.`terrasect$getContext`()?.getRegion(blockX, blockZ)
        ?: ctx.traverser.traverse(blockX, blockZ).region
    if (region.loot == null) return null
    instr.count(TerrasectMetricEvent.LOOT_APPLIED)
    return Predicate { !lookup.allowDrop(region, it.item) }
  }
}
