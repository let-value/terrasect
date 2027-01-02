package terrasect.mixin.loot;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import java.util.function.Consumer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.LootTable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import terrasect.handler.LootHandler;

@Mixin(LootTable.class)
public class LootTableMixin {
  private static final String STACK_SPLITTER =
      "Lnet/minecraft/world/level/storage/loot/LootTable;createStackSplitter(Lnet/minecraft/server/level/ServerLevel;Ljava/util/function/Consumer;)Ljava/util/function/Consumer;";

  @WrapOperation(
      method = {
        "getRandomItems(Lnet/minecraft/world/level/storage/loot/LootParams;JLjava/util/function/Consumer;)V",
        "getRandomItems(Lnet/minecraft/world/level/storage/loot/LootParams;Ljava/util/function/Consumer;)V"
      },
      at = @At(value = "INVOKE", target = STACK_SPLITTER),
      require = 2,
      allow = 2)
  private Consumer<ItemStack> terrasect$filterParamsLoot(
      ServerLevel level,
      Consumer<ItemStack> output,
      Operation<Consumer<ItemStack>> original,
      @Local(argsOnly = true) LootParams params) {
    return original.call(level, LootHandler.filterConsumer(params, output));
  }

  @WrapOperation(
      method =
          "getRandomItems(Lnet/minecraft/world/level/storage/loot/LootContext;Ljava/util/function/Consumer;)V",
      at = @At(value = "INVOKE", target = STACK_SPLITTER),
      require = 1,
      allow = 1)
  private Consumer<ItemStack> terrasect$filterContextLoot(
      ServerLevel level,
      Consumer<ItemStack> output,
      Operation<Consumer<ItemStack>> original,
      @Local(argsOnly = true) LootContext context) {
    return original.call(level, LootHandler.filterConsumer(context, output));
  }
}
