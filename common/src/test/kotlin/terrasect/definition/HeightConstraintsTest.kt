package terrasect.definition

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class HeightConstraintsTest {
  @Test
  fun `explicit values replace the whole inherited constraint`() {
    val ranged = HeightConstraints.builder().range(80, 160)
    val exact = HeightConstraints.builder().exact(-12)
    val zero = HeightConstraints.builder().exact(0).inheritParent(ranged).build()
    val negative = HeightConstraints.builder().exact(-12).inheritParent(ranged).build()
    val range = HeightConstraints.builder().range(20, -20).inheritParent(exact).build()

    assertAll(
      { assertEquals(0, zero.minY) },
      { assertNull(zero.maxY) },
      { assertEquals(-12, negative.minY) },
      { assertNull(negative.maxY) },
      { assertEquals(-20, range.minY) },
      { assertEquals(20, range.maxY) },
    )
  }

  @Test
  fun `unset builders inherit atomically and direct build retains its default`() {
    val empty = HeightConstraints.builder()
    val direct = empty.build()
    val inherited = empty.inheritParent(HeightConstraints.builder().range(160, 80)).build()
    val unchanged = HeightConstraints.builder().exact(64).inheritParent(empty).build()

    assertAll(
      { assertEquals(0, direct.minY) },
      { assertNull(direct.maxY) },
      { assertEquals(80, inherited.minY) },
      { assertEquals(160, inherited.maxY) },
      { assertEquals(64, unchanged.minY) },
      { assertNull(unchanged.maxY) },
    )
  }

  @Test
  fun `first explicit fallback wins as a unit`() {
    val archetype = HeightConstraints.builder().exact(0)
    val parent = HeightConstraints.builder().range(80, 160)
    val fromArchetype =
      HeightConstraints.builder().inheritParent(archetype).inheritParent(parent).build()
    val explicit =
      HeightConstraints.builder()
        .range(10, -10)
        .inheritParent(archetype)
        .inheritParent(parent)
        .build()
    val equalRange = HeightConstraints.builder().range(0, 0).inheritParent(parent).build()

    assertAll(
      { assertEquals(0, fromArchetype.minY) },
      { assertNull(fromArchetype.maxY) },
      { assertEquals(-10, explicit.minY) },
      { assertEquals(10, explicit.maxY) },
      { assertEquals(0, equalRange.minY) },
      { assertEquals(0, equalRange.maxY) },
    )
  }

  @Test
  fun `region copy and tree preserve explicit and empty heights`() {
    val registry = RegionRegistry()
    registry.region("root").height { range(80, 160) }
    val zero = registry.region("zero").height { exact(0) }.parent("root")
    registry.region("empty").height {}.parent("root")
    registry.region("archetype").archetype(Archetype.ocean()).height { exact(-5) }.parent("root")

    assertNull(registry.region("absent").height {}.copy().build().height)
    assertEquals(0, zero.copy().build().height!!.minY)
    val root = registry.buildTree("root")
    val children = root.children.associateBy { it.name }
    assertAll(
      { assertEquals(0, children.getValue("zero").height!!.minY) },
      { assertNull(children.getValue("zero").height!!.maxY) },
      { assertEquals(80, children.getValue("empty").height!!.minY) },
      { assertEquals(160, children.getValue("empty").height!!.maxY) },
      { assertEquals(-5, children.getValue("archetype").height!!.minY) },
      { assertNull(children.getValue("archetype").height!!.maxY) },
    )
  }
}
