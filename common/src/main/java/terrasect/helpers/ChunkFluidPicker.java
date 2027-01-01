package terrasect.helpers;

import net.minecraft.world.level.levelgen.Aquifer;
import terrasect.extender.ChunkAccessExtender;

public record ChunkFluidPicker(Aquifer.FluidPicker original, ChunkAccessExtender chunk)
    implements Aquifer.FluidPicker {
  @Override
  public Aquifer.FluidStatus computeFluid(int x, int y, int z) {
    return original.computeFluid(x, y, z);
  }
}
