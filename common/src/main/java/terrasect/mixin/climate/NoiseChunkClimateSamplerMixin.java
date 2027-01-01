package terrasect.mixin.climate;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import java.util.List;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.NoiseChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import terrasect.extender.ClimateSamplerExtender;
import terrasect.extender.NoiseChunkExtender;
import terrasect.handler.NoiseHandler;

@Mixin(NoiseChunk.class)
public class NoiseChunkClimateSamplerMixin {
  @WrapOperation(
      method = "cachedClimateSampler",
      at = @At(value = "NEW", target = "net/minecraft/world/level/biome/Climate$Sampler"))
  private Climate.Sampler terrasect$wrapClimateRoots(
      DensityFunction temperature,
      DensityFunction vegetation,
      DensityFunction continents,
      DensityFunction erosion,
      DensityFunction depth,
      DensityFunction ridges,
      List<Climate.ParameterPoint> spawnTargets,
      Operation<Climate.Sampler> original) {
    var chunk = ((NoiseChunkExtender) this).terrasect$getChunk();
    var context = chunk == null ? null : chunk.terrasect$getContext();
    return original.call(
        NoiseHandler.wrapClimateOutput(temperature, "temperature", context),
        NoiseHandler.wrapClimateOutput(vegetation, "vegetation", context),
        NoiseHandler.wrapClimateOutput(continents, "continents", context),
        NoiseHandler.wrapClimateOutput(erosion, "erosion", context),
        NoiseHandler.wrapClimateOutput(depth, "depth", context),
        NoiseHandler.wrapClimateOutput(ridges, "ridges", context),
        spawnTargets);
  }

  @ModifyReturnValue(method = "cachedClimateSampler", at = @At("RETURN"))
  private Climate.Sampler terrasect$attachChunkToSampler(Climate.Sampler sampler) {
    ((ClimateSamplerExtender) (Object) sampler).terrasect$setNoiseChunk((NoiseChunkExtender) this);
    return sampler;
  }
}
