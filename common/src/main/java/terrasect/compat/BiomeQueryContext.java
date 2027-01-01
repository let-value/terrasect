package terrasect.compat;

import terrasect.generation.ChunkContext;
import terrasect.generation.DimensionContext;

public final class BiomeQueryContext {
  public static final PositionalQueryScope<DimensionContext, ChunkContext> QUERIES =
      new PositionalQueryScope<>();

  private BiomeQueryContext() {}
}
