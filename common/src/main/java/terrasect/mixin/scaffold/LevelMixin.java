package terrasect.mixin.scaffold;

import java.util.List;
import java.util.concurrent.Executor;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.CustomSpawner;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.storage.LevelStorageSource;
import net.minecraft.world.level.storage.ServerLevelData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import terrasect.extender.ChunkGeneratorStructureStateExtender;
import terrasect.extender.MultiNoiseBiomeSourceExtender;
import terrasect.extender.PresetIdHolder;
import terrasect.generation.DimensionContext;

@Mixin(ServerLevel.class)
public class LevelMixin {
  // ServerLevel's constructor diverges across versions: 1.21.1 has a ChunkProgressListener param
  // (removed in 1.21.11) plus a trailing RandomSequences; 1.21.11 keeps RandomSequences; 26.1+
  // drop RandomSequences. Only the injector whose descriptor matches the running version may be
  // compiled — a mismatch either crashes at apply time or (with require=0) silently no-ops, leaving
  // every constraint inert. Descriptors verified against decompiled bytecode per version.
  // spotless:off
  //? if >=26.1 {
  @Inject(
      method =
          "<init>(Lnet/minecraft/server/MinecraftServer;Ljava/util/concurrent/Executor;Lnet/minecraft/world/level/storage/LevelStorageSource$LevelStorageAccess;Lnet/minecraft/world/level/storage/ServerLevelData;Lnet/minecraft/resources/ResourceKey;Lnet/minecraft/world/level/dimension/LevelStem;ZJLjava/util/List;Z)V",
      at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerChunkCache;getGeneratorState()Lnet/minecraft/world/level/chunk/ChunkGeneratorStructureState;", ordinal = 0, shift = At.Shift.BEFORE),
      require = 0)
  private void terrasect$captureContext(
      MinecraftServer server,
      Executor executor,
      LevelStorageSource.LevelStorageAccess storage,
      ServerLevelData levelData,
      ResourceKey<Level> dimension,
      LevelStem levelStem,
      boolean bl,
      long seed,
      List<CustomSpawner> spawners,
      boolean bl2,
      CallbackInfo ci) {
    terrasect$registerContext(server, levelData, dimension, seed);
  }
  //?} elif >=1.21.11 {
  /*@Inject(
      method = "<init>(Lnet/minecraft/server/MinecraftServer;Ljava/util/concurrent/Executor;Lnet/minecraft/world/level/storage/LevelStorageSource$LevelStorageAccess;Lnet/minecraft/world/level/storage/ServerLevelData;Lnet/minecraft/resources/ResourceKey;Lnet/minecraft/world/level/dimension/LevelStem;ZJLjava/util/List;ZLnet/minecraft/world/RandomSequences;)V",
      at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerChunkCache;getGeneratorState()Lnet/minecraft/world/level/chunk/ChunkGeneratorStructureState;", ordinal = 0, shift = At.Shift.BEFORE),
      require = 0)
  private void terrasect$captureContext(
      MinecraftServer server,
      Executor executor,
      LevelStorageSource.LevelStorageAccess storage,
      ServerLevelData levelData,
      ResourceKey<Level> dimension,
      LevelStem levelStem,
      boolean bl,
      long seed,
      List<CustomSpawner> spawners,
      boolean bl2,
      @org.jetbrains.annotations.Nullable net.minecraft.world.RandomSequences randomSequences,
      CallbackInfo ci) {
    terrasect$registerContext(server, levelData, dimension, seed);
  }
  *///?} else {
  /*@Inject(
      method = "<init>(Lnet/minecraft/server/MinecraftServer;Ljava/util/concurrent/Executor;Lnet/minecraft/world/level/storage/LevelStorageSource$LevelStorageAccess;Lnet/minecraft/world/level/storage/ServerLevelData;Lnet/minecraft/resources/ResourceKey;Lnet/minecraft/world/level/dimension/LevelStem;Lnet/minecraft/server/level/progress/ChunkProgressListener;ZJLjava/util/List;ZLnet/minecraft/world/RandomSequences;)V",
      at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerChunkCache;getGeneratorState()Lnet/minecraft/world/level/chunk/ChunkGeneratorStructureState;", ordinal = 0, shift = At.Shift.BEFORE),
      require = 0)
  private void terrasect$captureContext(
      MinecraftServer server,
      Executor executor,
      LevelStorageSource.LevelStorageAccess storage,
      ServerLevelData levelData,
      ResourceKey<Level> dimension,
      LevelStem levelStem,
      @org.spongepowered.asm.mixin.injection.Coerce Object chunkProgressListener,
      boolean bl,
      long seed,
      List<CustomSpawner> spawners,
      boolean bl2,
      @org.jetbrains.annotations.Nullable net.minecraft.world.RandomSequences randomSequences,
      CallbackInfo ci) {
    terrasect$registerContext(server, levelData, dimension, seed);
  }
  *///?}
  // spotless:on

  @Inject(method = "close()V", at = @At("RETURN"), require = 1, allow = 1)
  private void terrasect$unregisterContext(CallbackInfo ci) {
    var level = (ServerLevel) (Object) this;
    var state = (ChunkGeneratorStructureStateExtender) level.getChunkSource().getGeneratorState();
    DimensionContext.unregister(state.terrasect$getDimensionContext());
  }

  private void terrasect$registerContext(
      MinecraftServer server, ServerLevelData levelData, ResourceKey<Level> dimension, long seed) {
    var level = (ServerLevel) (Object) this;
    var chunkSource = level.getChunkSource();
    var generator = chunkSource.getGenerator();
    var biomeSource = generator.getBiomeSource();
    var sampler = chunkSource.randomState().sampler();
    var generatorState = chunkSource.getGeneratorState();
    var structureSets = generatorState.possibleStructureSets();
    var registry = server.registryAccess();
    var presetId =
        levelData instanceof PresetIdHolder extender ? extender.terrasect$getPresetId() : null;

    var climateParameters =
        biomeSource instanceof MultiNoiseBiomeSource multiNoise
            ? ((MultiNoiseBiomeSourceExtender) multiNoise).terrasect$getParameters()
            : null;
    var climateList =
        climateParameters != null
            ? climateParameters.map(list -> list, holder -> holder.value().parameters())
            : null;

    var context =
        DimensionContext.register(
            presetId, dimension, structureSets, registry, seed, sampler, climateList);
    if (biomeSource instanceof MultiNoiseBiomeSource multiNoise) {
      ((MultiNoiseBiomeSourceExtender) multiNoise).terrasect$setDimensionContext(context);
    }
    ((ChunkGeneratorStructureStateExtender) generatorState).terrasect$setDimensionContext(context);
  }
}
