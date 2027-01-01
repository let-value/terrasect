package terrasect.mixin.scaffold;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.*;
import net.minecraft.world.level.levelgen.blending.Blender;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import terrasect.extender.ChunkAccessExtender;
import terrasect.extender.NoiseChunkExtender;
import terrasect.helpers.ChunkFluidPicker;

@Mixin(NoiseChunk.class)
public class NoiseChunkMixin implements NoiseChunkExtender {

  @Unique private ChunkAccessExtender terrasect$chunk;

  @ModifyVariable(method = "<init>", at = @At("CTOR_HEAD"), argsOnly = true, index = 8)
  private Aquifer.FluidPicker terrasect$attachChunk(Aquifer.FluidPicker fluidPicker) {
    if (fluidPicker instanceof ChunkFluidPicker carrier) {
      this.terrasect$chunk = carrier.chunk();
      return carrier.original();
    }
    return fluidPicker;
  }

  @WrapOperation(
      method = "forChunk",
      at = @At(value = "NEW", target = "net/minecraft/world/level/levelgen/NoiseChunk"))
  private static NoiseChunk terrasect$carryChunkCreation(
      int cellCountXZ,
      RandomState randomState,
      int minBlockX,
      int minBlockZ,
      NoiseSettings noiseSettings,
      DensityFunctions.BeardifierOrMarker beardifierOrMarker,
      NoiseGeneratorSettings noiseGeneratorSettings,
      Aquifer.FluidPicker fluidPicker,
      Blender blender,
      Operation<NoiseChunk> original,
      ChunkAccess chunk) {
    return original.call(
        cellCountXZ,
        randomState,
        minBlockX,
        minBlockZ,
        noiseSettings,
        beardifierOrMarker,
        noiseGeneratorSettings,
        new ChunkFluidPicker(fluidPicker, (ChunkAccessExtender) chunk),
        blender);
  }

  @Override
  public void terrasect$setChunk(ChunkAccessExtender chunkAccess) {
    this.terrasect$chunk = chunkAccess;
  }

  @Override
  public ChunkAccessExtender terrasect$getChunk() {
    return this.terrasect$chunk;
  }
}
