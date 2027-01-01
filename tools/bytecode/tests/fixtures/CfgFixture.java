public class CfgFixture {
  static int state;
  static int branchFinally(boolean branch, boolean fail) {
    try {
      if (branch) state = produce();
      else state = 7;
      if (fail) throw new IllegalStateException();
      return consume(state);
    } finally {
      cleanup();
    }
  }
  static void unguarded() { begin(); callee(); cleanup(); }
  static void guarded() { begin(); try { callee(); } finally { cleanup(); } }
  static void caughtThrow() { try { throw new RuntimeException(); } finally { cleanup(); } }
  static void typedCatch() { try { callee(); } catch (IllegalArgumentException e) { cleanup(); } }
  static void throwableCatch() { try { callee(); } catch (Throwable e) { cleanup(); } }
  static void begin() {}
  static void callee() {}
  static int produce() { return 3; }
  static int consume(int value) { return value; }
  static void cleanup() { state = 0; }
  abstract static class NoCode { abstract void absent(); }
}
