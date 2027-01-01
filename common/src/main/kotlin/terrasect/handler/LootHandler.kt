package terrasect.handler

import java.util.function.Consumer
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
    filterConsumer(context.level, LootContextCompat.getOrigin(context), output)

  @JvmStatic
  fun filterConsumer(params: LootParams, output: Consumer<ItemStack>): Consumer<ItemStack> =
    filterConsumer(params.level, LootContextCompat.getOrigin(params), output)

  private fun filterConsumer(
    level: ServerLevel,
    origin: Vec3?,
    output: Consumer<ItemStack>,
  ): Consumer<ItemStack> {
    if (origin == null) return output
    val dimId = ResourceKeyCompat.getKeyId(level.dimension())
    val ctx = DimensionContext.get(dimId) ?: return output
    val lookup = ctx.lootLookup ?: return output
    val blockX = origin.x.toInt()
    val blockZ = origin.z.toInt()
    val chunk = level.getChunk(blockX shr 4, blockZ shr 4)
    val region =
      (chunk as? ChunkAccessExtender)?.`terrasect$getContext`()?.getRegion(blockX, blockZ)
        ?: ctx.traverser.traverse(blockX, blockZ).region
    if (region.loot == null) return output
    instr.count(TerrasectMetricEvent.LOOT_APPLIED)
    return Consumer { stack -> if (lookup.allowDrop(region, stack.item)) output.accept(stack) }
  }
}
