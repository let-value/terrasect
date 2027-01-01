package terrasect.definition

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class RegionRegistryParentTest {
  @Test
  fun `self and indirect DSL cycles report the complete path and recover`() {
    val registry = RegionRegistry()
    registry.region("self").parent("self")
    val self = assertThrows(IllegalStateException::class.java) { registry.resolveDraft("self") }
    assertEquals("Region parent cycle: self -> self", self.message)

    registry.region("a").parent("b")
    registry.region("b").parent("c")
    registry.region("c").parent("a")
    val cycle = assertThrows(IllegalStateException::class.java) { registry.resolveDraft("a") }
    assertEquals("Region parent cycle: a -> b -> c -> a", cycle.message)

    registry.region("tail").parent("b")
    val tail = assertThrows(IllegalStateException::class.java) { registry.build("tail") }
    assertEquals("Region parent cycle: tail -> b -> c -> a -> b", tail.message)

    registry.region("c").parent = null
    assertEquals("tail", registry.resolveDraft("tail").name)
    assertEquals("tail", registry.build("tail").name)
  }

  @Test
  fun `cycles use registry keys rather than mutable draft names`() {
    val registry = RegionRegistry()
    registry.region("a").parent = "b"
    registry.region("b").parent = "a"
    registry.region("a").name = "renamed"
    val error = assertThrows(IllegalStateException::class.java) { registry.resolveDraft("a") }
    assertEquals("Region parent cycle: a -> b -> a", error.message)
  }

  @Test
  fun `multilevel inheritance preserves child precedence and source drafts`() {
    val registry = RegionRegistry()
    val root = registry.region("root").climate { temperature(-10).humidity(20) }
    val middle = registry.region("middle").climate { humidity(30) }.parent("root")
    val leaf = registry.region("leaf").climate { temperature(40) }.parent("middle")
    val strategy = Strategy.voronoi()
    root.strategy(strategy).structures { force("example:fort", budget = 100) }

    val resolved = registry.resolveDraft("leaf")
    val result = resolved.build()
    assertEquals(40, result.climate!!.temperature!!.min)
    assertEquals(30, result.climate!!.humidity!!.min)
    assertSame(strategy, result.strategy)
    assertTrue(result.structures!!.forced.isEmpty())
    assertEquals("middle", leaf.parent)
    assertEquals("root", middle.parent)
    assertNull(root.parent)
    assertNull(leaf.strategy)
    assertFalse(leaf.structuresLazyBuilder.isInitialized())
    assertEquals(listOf(ForcedStructure("example:fort", 100)), root.build().structures!!.forced)
    assertEquals(40, registry.resolveDraft("leaf").build().climate!!.temperature!!.min)
  }

  @Test
  fun `missing root and parent allocate defaults without registering drafts`() {
    val registry = RegionRegistry()
    val missing = registry.resolveDraft("missing")
    assertEquals("missing", missing.name)
    assertEquals(Byte.MIN_VALUE, missing.id)
    assertFalse(registry.drafts.containsKey("missing"))

    val child = registry.region("child")
    child.parent = "absent"
    val resolved = registry.resolveDraft("child")
    assertEquals("absent", resolved.parent)
    assertEquals("absent", child.parent)
    assertFalse(registry.drafts.containsKey("absent"))
    assertEquals((Byte.MIN_VALUE + 3).toByte(), registry.region("next").id)
  }
}
