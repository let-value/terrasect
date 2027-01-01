package terrasect.mixin.noise;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import java.util.Objects;
import net.minecraft.core.Holder;
import net.minecraft.world.level.levelgen.DensityFunction;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import terrasect.compat.ResourceKeyCompat;
import terrasect.extender.DensityFunctionHolderExtender;

@Mixin(targets = "net.minecraft.world.level.levelgen.DensityFunctions$HolderHolder")
public class DensityFunctionHolderMixin implements DensityFunctionHolderExtender {

  @Unique private String terrasect$key;

  @Inject(method = "<init>", at = @At("RETURN"), require = 1, allow = 1)
  private void terrasect$captureKey(Holder<DensityFunction> function, CallbackInfo ci) {
    function
        .unwrapKey()
        .ifPresent(
            key -> {
              this.terrasect$key = ResourceKeyCompat.INSTANCE.getKeyId(key);
            });
  }

  @ModifyExpressionValue(
      method = {"mapAll", "mapChildren"},
      at =
          @At(
              value = "NEW",
              target =
                  "(Lnet/minecraft/core/Holder;)Lnet/minecraft/world/level/levelgen/DensityFunctions$HolderHolder;"),
      require = 1,
      allow = 1)
  @Coerce
  private DensityFunction terrasect$propagateKey(@Coerce DensityFunction rebuilt) {
    if (this.terrasect$key != null && rebuilt instanceof DensityFunctionHolderExtender ext) {
      ext.terrasect$setKey(this.terrasect$key);
    }
    return rebuilt;
  }

  // Stamp keys before visitor memoization so enclosing graph equality preserves registered
  // identity.
  @ModifyReturnValue(
      method = "equals(Ljava/lang/Object;)Z",
      at = @At("RETURN"),
      remap = false,
      require = 1,
      allow = 1)
  private boolean terrasect$compareKeys(boolean vanillaEqual, Object other) {
    return vanillaEqual
        && Objects.equals(
            this.terrasect$key, ((DensityFunctionHolderExtender) other).terrasect$getKey());
  }

  @Override
  public String terrasect$getKey() {
    return this.terrasect$key;
  }

  @Override
  public void terrasect$setKey(String key) {
    this.terrasect$key = key;
  }
}
