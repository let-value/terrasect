package terrasect.compat;

import static org.junit.jupiter.api.Assertions.*;

import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;

class PositionalQueryScopeTest {
  private final PositionalQueryScope<String, String> scope = new PositionalQueryScope<>();
  private final Object receiver = new Object();

  @Test
  void matchesOnceWithoutConsumingForeignLookups() {
    assertFalse(scope.hasFrame());
    var result =
        scope.run(
            receiver,
            "dimension",
            "chunk",
            1,
            2,
            3,
            () -> {
              assertTrue(scope.hasFrame());
              assertNull(scope.consume(new Object(), 1, 2, 3));
              assertNull(scope.consume(receiver, 9, 2, 3));
              assertNull(scope.consume(receiver, 1, 9, 3));
              assertNull(scope.consume(receiver, 1, 2, 9));
              var frame = scope.consume(receiver, 1, 2, 3);
              assertEquals("dimension", frame.dimension());
              assertEquals("chunk", frame.chunk());
              assertNull(scope.consume(receiver, 1, 2, 3));
              return "selected";
            });
    assertEquals("selected", result);
    assertFalse(scope.hasFrame());
    assertNull(scope.consume(receiver, 1, 2, 3));
  }

  @Test
  void nestedScopesRestoreOuterIncludingInactiveAndConsumedState() {
    scope.run(
        receiver,
        "outer",
        null,
        1,
        2,
        3,
        () -> {
          assertEquals(
              "inner result",
              scope.run(
                  receiver,
                  "inner",
                  "inner chunk",
                  1,
                  2,
                  3,
                  () -> {
                    assertEquals("inner", scope.consume(receiver, 1, 2, 3).dimension());
                    return "inner result";
                  }));
          scope.run(
              receiver,
              null,
              null,
              1,
              2,
              3,
              () -> {
                assertNull(scope.consume(receiver, 1, 2, 3));
                return null;
              });
          assertEquals("outer", scope.consume(receiver, 1, 2, 3).dimension());
          scope.run(receiver, "inner", null, 1, 2, 3, () -> null);
          assertNull(scope.consume(receiver, 1, 2, 3));
          return null;
        });
  }

  @Test
  void exceptionsBeforeAndDuringConsumerRestorePreviousFrame() {
    scope.run(
        receiver,
        "outer",
        null,
        1,
        2,
        3,
        () -> {
          assertThrows(
              IllegalStateException.class,
              () ->
                  scope.run(
                      receiver,
                      "inner",
                      null,
                      1,
                      2,
                      3,
                      () -> {
                        throw new IllegalStateException("before");
                      }));
          assertThrows(
              IllegalArgumentException.class,
              () ->
                  scope.run(
                      receiver,
                      "inner",
                      null,
                      1,
                      2,
                      3,
                      () -> {
                        assertNotNull(scope.consume(receiver, 1, 2, 3));
                        throw new IllegalArgumentException("during");
                      }));
          assertEquals("outer", scope.consume(receiver, 1, 2, 3).dimension());
          return null;
        });
    assertThrows(
        IllegalStateException.class,
        () ->
            scope.run(
                receiver,
                "outer",
                null,
                1,
                2,
                3,
                () -> {
                  throw new IllegalStateException();
                }));
    assertNull(scope.consume(receiver, 1, 2, 3));
  }

  @Test
  void threadsAreIsolated() throws Exception {
    var executor = Executors.newSingleThreadExecutor();
    try {
      scope.run(
          receiver,
          "main",
          null,
          1,
          2,
          3,
          () -> {
            try {
              assertEquals(
                  "worker",
                  executor
                      .submit(
                          () -> {
                            assertNull(scope.consume(receiver, 1, 2, 3));
                            return scope.run(
                                receiver,
                                "worker",
                                null,
                                1,
                                2,
                                3,
                                () -> scope.consume(receiver, 1, 2, 3).dimension());
                          })
                      .get());
            } catch (Exception e) {
              throw new AssertionError(e);
            }
            assertEquals("main", scope.consume(receiver, 1, 2, 3).dimension());
            return null;
          });
    } finally {
      executor.shutdownNow();
    }
  }
}
