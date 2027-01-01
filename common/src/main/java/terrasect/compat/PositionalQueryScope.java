package terrasect.compat;

import java.util.function.Supplier;

public final class PositionalQueryScope<D, C> {
  private final ThreadLocal<Frame<D, C>> current = new ThreadLocal<>();

  public boolean hasFrame() {
    return current.get() != null;
  }

  public <T> T run(Object receiver, D dimension, C chunk, int x, int y, int z, Supplier<T> action) {
    var previous = current.get();
    current.set(new Frame<>(receiver, dimension, chunk, x, y, z));
    try {
      return action.get();
    } finally {
      if (previous == null) current.remove();
      else current.set(previous);
    }
  }

  public Frame<D, C> consume(Object receiver, int x, int y, int z) {
    var frame = current.get();
    if (frame == null
        || frame.dimension == null
        || frame.receiver != receiver
        || frame.consumed
        || frame.x != x
        || frame.y != y
        || frame.z != z) return null;
    frame.consumed = true;
    return frame;
  }

  public static final class Frame<D, C> {
    private final Object receiver;
    private final D dimension;
    private final C chunk;
    private final int x, y, z;
    private boolean consumed;

    private Frame(Object receiver, D dimension, C chunk, int x, int y, int z) {
      this.receiver = receiver;
      this.dimension = dimension;
      this.chunk = chunk;
      this.x = x;
      this.y = y;
      this.z = z;
    }

    public D dimension() {
      return dimension;
    }

    public C chunk() {
      return chunk;
    }
  }
}
