import java.util.function.Supplier;

class FixtureTarget {
  FixtureTarget() {}
  FixtureTarget(int value) {}
  static FixtureTarget create() { return new FixtureTarget(); }
  static Supplier<FixtureTarget> factory() { return FixtureTarget::new; }
}

class FixtureCaller {
  static FixtureTarget first() { return new FixtureTarget(); }
  static FixtureTarget second() { return new FixtureTarget(7); }
  static FixtureTarget[] sameLine() { return new FixtureTarget[] {new FixtureTarget(), new FixtureTarget()}; }
  static Supplier<FixtureTarget> handle() { return FixtureTarget::new; }
}
