package terrasect.mixin.spawn;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.NaturalSpawner;
import net.minecraft.world.level.ServerLevelAccessor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import terrasect.handler.MobHandler;

// Chunk-generation population clamps wide mobs before the final spawn-rule check.
// Filter that final block after native eligibility, not the raw sampled position.
@Mixin(NaturalSpawner.class)
public class NaturalSpawnerChunkGenMixin {
  // spotless:off
  @WrapOperation(
      method =
          "spawnMobsForChunkGeneration(Lnet/minecraft/world/level/ServerLevelAccessor;Lnet/minecraft/core/Holder;Lnet/minecraft/world/level/ChunkPos;Lnet/minecraft/util/RandomSource;)V",
      at =
          @At(
              value = "INVOKE",
              target =
                  //? if >=1.21.11 {
                  "Lnet/minecraft/world/entity/SpawnPlacements;checkSpawnRules(Lnet/minecraft/world/entity/EntityType;Lnet/minecraft/world/level/ServerLevelAccessor;Lnet/minecraft/world/entity/EntitySpawnReason;Lnet/minecraft/core/BlockPos;Lnet/minecraft/util/RandomSource;)Z"
                  //?} else {
                  /*"Lnet/minecraft/world/entity/SpawnPlacements;checkSpawnRules(Lnet/minecraft/world/entity/EntityType;Lnet/minecraft/world/level/ServerLevelAccessor;Lnet/minecraft/world/entity/MobSpawnType;Lnet/minecraft/core/BlockPos;Lnet/minecraft/util/RandomSource;)Z"
                  *///?}
          ),
      require = 1,
      allow = 1)
  private static boolean terrasect$filterChunkGenSpawn(
      EntityType<?> entityType,
      ServerLevelAccessor level,
      //? if >=1.21.11 {
      net.minecraft.world.entity.EntitySpawnReason reason,
      //?} else {
      /*net.minecraft.world.entity.MobSpawnType reason,
      *///?}
      BlockPos pos,
      RandomSource random,
      Operation<Boolean> original) {
    if (!original.call(entityType, level, reason, pos, random)) {
      return false;
    }
    var chunk = level.getChunk(pos.getX() >> 4, pos.getZ() >> 4);
    return MobHandler.allowSpawn(chunk, pos.getX(), pos.getZ(), entityType);
  }
  // spotless:on
}
