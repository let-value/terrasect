package terrasect.definition

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import terrasect.strategies.ArchipelagoStrategy
import terrasect.strategies.HexStrategy
import terrasect.strategies.SurroundStrategy

class RegionRegistryAncestryTest {
  @Test
  fun `child cycles stop only at the repeated ancestor`() {
    val self = RegionRegistry()
    self.region("a").budget(42).children.add("a")
    val a = self.buildTree("a")
    assertEquals(10000L, a.budget)
    assertNotNull(a.strategy)
    assertEmpty(a.children.single(), "a")

    val registry = RegionRegistry()
    registry.region("a").budget(42).children.add("b")
    registry.region("b").budget(73).children.add("a")
    val root = registry.buildTree("a")
    val child = root.children.single()
    assertNotNull(root.strategy)
    assertNotNull(child.strategy)
    assertEquals("b", child.name)
    assertEmpty(child.children.single(), "a")
  }

  @Test
  fun `shared descendant is built separately with each branch inheritance`() {
    val registry = RegionRegistry()
    registry.region("root").children.addAll(listOf("left", "right"))
    registry.region("left").biomes { allowTags("left") }.children.add("shared")
    registry.region("right").biomes { allowTags("right") }.children.add("shared")
    registry.region("shared").budget(23)
    val root = registry.buildTree("root")
    val left = root.children.single { it.name == "left" }.children.single()
    val right = root.children.single { it.name == "right" }.children.single()
    assertNotSame(left, right)
    assertEquals(23L, left.budget)
    assertEquals(23L, right.budget)
    assertEquals(setOf("left"), left.biomes!!.allowedTags)
    assertEquals(setOf("right"), right.biomes!!.allowedTags)
  }

  @Test
  fun `strategy targets build normally and truncate ancestor reentry`() {
    val settings: List<(String) -> StrategySettings> =
      listOf({ Strategy.hex(it) }, { Strategy.archipelago(it) }, { Strategy.surround(it) })
    for ((index, create) in settings.withIndex()) {
      for (reentry in listOf(false, true)) {
        val registry = RegionRegistry()
        val targetName = if (reentry) "root" else "target"
        registry.region("root").budget(41).strategy(create(targetName))
        if (!reentry) registry.region("target").budget(67).strategy(Strategy.voronoi())
        val root = registry.buildTree("root")
        assertEquals(
          listOf(
            HexStrategy::class.java,
            ArchipelagoStrategy::class.java,
            SurroundStrategy::class.java,
          )[index],
          root.strategy!!::class.java,
        )
        val target =
          when (val strategy = root.strategy) {
            is HexStrategy -> strategy.ringRegion!!
            is ArchipelagoStrategy -> strategy.sea
            is SurroundStrategy -> strategy.surround
            else -> error("unexpected outer strategy $strategy")
          }
        assertTrue(root.strategy!!.targets.any { it === target })
        if (reentry) {
          assertEmpty(target, "root")
        } else {
          assertEquals("target", target.name)
          assertEquals(67L, target.budget)
          assertNotNull(target.strategy)
        }
      }
    }
  }

  @Test
  fun `caught nested failure clears child but preserves active root`() {
    val registry = RegionRegistry()
    val attempts = AtomicInteger()
    registry
      .region("child")
      .strategy(
        object : StrategySettings {
          override fun build(builder: RegionBuilder, children: Set<Region>): Strategy {
            if (attempts.incrementAndGet() % 2 == 1) error("first attempt")
            assertEmpty(builder.registry.buildTree("root"), "root")
            return Strategy.voronoi().build(builder, children)
          }
        }
      )
    registry
      .region("root")
      .strategy(
        object : StrategySettings {
          override fun build(builder: RegionBuilder, children: Set<Region>): Strategy {
            assertThrows(IllegalStateException::class.java) { builder.registry.buildTree("child") }
            assertNotNull(builder.registry.buildTree("child").strategy)
            assertEmpty(builder.registry.buildTree("root"), "root")
            return Strategy.voronoi().build(builder, children)
          }
        }
      )
    repeat(2) { assertNotNull(registry.buildTree("root").strategy) }
    assertEquals(4, attempts.get())
  }

  @Test
  fun `overlapping independent builds do not share active markers`() {
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    val calls = AtomicInteger()
    val registry = RegionRegistry()
    registry
      .region("root")
      .budget(42)
      .strategy(
        object : StrategySettings {
          override fun build(builder: RegionBuilder, children: Set<Region>): Strategy {
            if (calls.incrementAndGet() == 1) {
              entered.countDown()
              check(release.await(5, TimeUnit.SECONDS))
            }
            return Strategy.voronoi().build(builder, children)
          }
        }
      )
    registry.region("root").children
    val executor = Executors.newFixedThreadPool(2)
    try {
      val first = executor.submit<Region> { registry.buildTree("root") }
      assertTrue(entered.await(5, TimeUnit.SECONDS))
      val second = executor.submit<Region> { registry.buildTree("root") }
      val result = second.get(5, TimeUnit.SECONDS)
      assertEquals(42L, result.budget)
      assertNotNull(result.strategy)
      release.countDown()
      assertNotNull(first.get(5, TimeUnit.SECONDS).strategy)
      assertEquals(2, calls.get())
    } finally {
      release.countDown()
      executor.shutdownNow()
      assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS))
    }
  }

  private fun assertEmpty(region: Region, name: String) {
    assertEquals(name, region.name)
    assertEquals(10000L, region.budget)
    assertTrue(region.children.isEmpty())
    assertNull(region.strategy)
  }
}
