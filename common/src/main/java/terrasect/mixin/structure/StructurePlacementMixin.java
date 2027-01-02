package terrasect.mixin.structure;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import java.util.Optional;
import net.minecraft.core.Vec3i;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.levelgen.structure.placement.ConcentricRingsStructurePlacement;
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.injection.At;
import terrasect.extender.StructurePlacementExtender;
import terrasect.handler.StructureHandler;

@Mixin(StructurePlacement.class)
public abstract class StructurePlacementMixin implements StructurePlacementExtender {
  @Shadow
  protected abstract float frequency();

  @Shadow
  protected abstract int salt();

  @Shadow
  protected abstract Vec3i locateOffset();

  @Shadow
  protected abstract StructurePlacement.FrequencyReductionMethod frequencyReductionMethod();

  @Shadow
  protected abstract Optional<StructurePlacement.ExclusionZone> exclusionZone();

  // Keep each ring's identity; override only its frequency gate.
  // spotless:off
  //? if >=1.21.1 {
  @WrapOperation(
      method = "isStructureChunk",
      at =
          @At(
              value = "INVOKE",
              target =
                  "Lnet/minecraft/world/level/levelgen/structure/placement/StructurePlacement;applyAdditionalChunkRestrictions(IIJ)Z"),
      require = 1,
      allow = 1)
  private boolean terrasect$applyRingFrequency(
      StructurePlacement placement,
      int chunkX,
      int chunkZ,
      long seed,
      Operation<Boolean> original,
      ChunkGeneratorStructureState state) {
    if (placement instanceof ConcentricRingsStructurePlacement) {
      var frequency = StructureHandler.getRegionalFrequency(state, chunkX, chunkZ);
      if (frequency != null) {
        return !(frequency < 1.0f)
            || frequencyReductionMethod().shouldGenerate(seed, salt(), chunkX, chunkZ, frequency);
      }
    }
    return original.call(placement, chunkX, chunkZ, seed);
  }

  //?} else {
  /*@com.llamalad7.mixinextras.injector.ModifyExpressionValue(
      method = "isStructureChunk",
      at =
          @At(
              value = "FIELD",
              target =
                  "Lnet/minecraft/world/level/levelgen/structure/placement/StructurePlacement;frequency:F",
              opcode = org.objectweb.asm.Opcodes.GETFIELD),
      require = 2,
      allow = 2)
  private float terrasect$applyRingFrequency(
      float original, ChunkGeneratorStructureState state, int chunkX, int chunkZ) {
    if ((Object) this instanceof ConcentricRingsStructurePlacement) {
      var frequency = StructureHandler.getRegionalFrequency(state, chunkX, chunkZ);
      if (frequency != null) {
        return frequency;
      }
    }
    return original;
  }
  *///?}
  // spotless:on

  @Override
  public float terrasect$frequency() {
    return frequency();
  }

  @Override
  @Accessor("frequency")
  @Mutable
  public abstract void terrasect$setFrequency(float frequency);

  @Override
  public int terrasect$salt() {
    return salt();
  }

  @Override
  @Accessor("salt")
  @Mutable
  public abstract void terrasect$setSalt(int salt);

  @Override
  public Vec3i terrasect$locateOffset() {
    return locateOffset();
  }

  @Override
  @Accessor("locateOffset")
  @Mutable
  public abstract void terrasect$setLocateOffset(Vec3i locateOffset);

  @Override
  public StructurePlacement.FrequencyReductionMethod terrasect$frequencyReductionMethod() {
    return frequencyReductionMethod();
  }

  @Override
  @Accessor("frequencyReductionMethod")
  @Mutable
  public abstract void terrasect$setFrequencyReductionMethod(
      StructurePlacement.FrequencyReductionMethod frequencyReductionMethod);

  @Override
  public Optional<StructurePlacement.ExclusionZone> terrasect$exclusionZone() {
    return exclusionZone();
  }

  @Override
  @Accessor("exclusionZone")
  @Mutable
  public abstract void terrasect$setExclusionZone(
      Optional<StructurePlacement.ExclusionZone> exclusionZone);
}
