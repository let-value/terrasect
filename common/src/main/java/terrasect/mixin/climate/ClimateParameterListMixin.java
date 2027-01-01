package terrasect.mixin.climate;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import terrasect.compat.BiomeQueryContext;
import terrasect.extender.ClimateParameterListExtender;
import terrasect.handler.BiomeHandler;

@Mixin(value = Climate.ParameterList.class, priority = 1100)
public class ClimateParameterListMixin implements ClimateParameterListExtender {
  @Unique
  private static final boolean terrasect$POSITIONAL_LOOKUP = terrasect$findPositionalLookup();

  @Unique
  private static boolean terrasect$findPositionalLookup() {
    try {
      Climate.ParameterList.class.getMethod(
          "findValuePositional", Climate.TargetPoint.class, int.class, int.class, int.class);
      return true;
    } catch (NoSuchMethodException exception) {
      return false;
    }
  }

  @Override
  public boolean terrasect$hasPositionalLookup() {
    return terrasect$POSITIONAL_LOOKUP;
  }

  @ModifyReturnValue(method = "findValuePositional", at = @At("RETURN"), require = 0, remap = false)
  private Object terrasect$filterPositionalBiome(
      Object base, Climate.TargetPoint targetPoint, int quartX, int quartY, int quartZ) {
    var frame = BiomeQueryContext.QUERIES.consume(this, quartX, quartY, quartZ);
    if (frame == null) {
      return base;
    }
    @SuppressWarnings("unchecked")
    var biome = (Holder<Biome>) base;
    return BiomeHandler.selectBiome(
        frame.dimension(), frame.chunk(), quartX, quartZ, targetPoint, biome);
  }
}
