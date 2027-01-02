package terrasect.generation

import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import terrasect.cache.RegionsCache
import terrasect.definition.Region
import terrasect.definition.RegionRegistry
import terrasect.definition.Strategy
import terrasect.sdf.Decoration

class SurroundCacheParityTest {
  @Test
  fun `shared surround cache retains parent geometry across worker traversals`() {
    val registry = RegionRegistry()
    registry.region("root").strategy(Strategy.hex().tiling())
    registry.region("tile").parent("root").radius(256).strategy(Strategy.surround("ring"))
    registry.region("center").parent("tile").radius(128)
    registry.region("ring").radius(128)
    val root = registry.buildTree("root")
    val shared = RegionsCache(32)
    val writer = Executors.newSingleThreadExecutor()
    val reader = Executors.newSingleThreadExecutor()
    try {
      val (first, distant) =
        writer
          .submit<Pair<Snapshot, Snapshot>> {
            val traverser = Traverser(1234, root)
            val cache = RegionsCache(32, shared)
            snapshot(traverser, 8, cache) to snapshot(traverser, 552, cache)
          }
          .get(30, TimeUnit.SECONDS)
      val (replayed, uncached) =
        reader
          .submit<Pair<Snapshot, Snapshot>> {
            val traverser = Traverser(1234, root)
            snapshot(traverser, 8, RegionsCache(32, shared)) to snapshot(traverser, 8, null)
          }
          .get(30, TimeUnit.SECONDS)
      println("surround cache: first=$first distant=$distant replayed=$replayed uncached=$uncached")
      assertNotEquals(
        first.parentAddress,
        distant.parentAddress,
        "fixture requires distinct parent tiles",
      )
      assertTrue(
        first.distance < 0f && distant.distance < 0f,
        "fixture requires interior ownership",
      )
      assertEquals(uncached, first, "fresh cached traversal agrees with uncached geometry")
      assertEquals(uncached, replayed, "shared cache after writer reuse")
    } finally {
      writer.shutdownNow()
      reader.shutdownNow()
    }
  }

  @Test
  fun `nested surround composition survives traversal and locator resets`() {
    val registry = RegionRegistry()
    registry.region("root").strategy(Strategy.hex().tiling())
    registry
      .region("tile")
      .parent("root")
      .radius(256)
      .strategy(Strategy.surround("ring"))
      .decoration(Decoration.shear(0.03f, -0.02f))
    registry
      .region("center")
      .parent("tile")
      .radius(128)
      .strategy(Strategy.surround("innerRing"))
      .decoration(Decoration.gap(1f))
    registry.region("ring").radius(128)
    registry.region("inner").parent("center").radius(64)
    registry.region("innerRing").radius(64)
    val root = registry.buildTree("root")
    val traverser = Traverser(1234, root)
    val locator = Locator(1234, root)
    val cache = RegionsCache(32)
    val first = snapshot(traverser, 8, cache)
    assertEquals("inner", first.region.name)
    assertEquals(snapshot(traverser, 8, null), first)
    val located = checkNotNull(locator.locate(first.address, cache))
    val probes = listOf(8 to 8, 40 to 8, 8 to 40)
    assertEquals(first.distances, probes.map { (x, z) -> located.sdf(x, z) })

    val locating = locator.iterate(Address.deserialize(first.address), cache)
    checkNotNull(locating.next())
    val parent = locating.result()
    assertEquals("tile", parent.region.name)
    val parentDistances = probes.map { (x, z) -> parent.sdf(x, z) }
    checkNotNull(locating.next())
    assertNotEquals(parentDistances, probes.map { (x, z) -> locating.sdf(x, z) })
    assertEquals(parentDistances, probes.map { (x, z) -> parent.sdf(x, z) })

    repeat(4) {
      for ((x, name) in listOf(64 to "innerRing", 144 to "ring", 552 to "inner")) {
        val current = snapshot(traverser, x, cache)
        assertEquals(name, current.region.name)
        assertEquals(snapshot(traverser, x, null), current)
        checkNotNull(locator.locate(current.address, cache))
      }
      assertEquals(first, snapshot(traverser, 8, cache))
      assertEquals(first.distances, probes.map { (x, z) -> located.sdf(x, z) })
    }
  }

  private data class Snapshot(
    val parentAddress: String,
    val address: String,
    val region: Region,
    val center: Pair<Int, Int>,
    val distance: Float,
    val distances: List<Float>,
  )

  private fun snapshot(traverser: Traverser, x: Int, cache: RegionsCache?): Snapshot {
    val parent = checkNotNull(traverser.iterate(x, 8, cache).next())
    check(parent.region.name == "tile" && parent.distance < 0f)
    val parentAddress = Address.serialize(parent.id)
    var step = checkNotNull(parent.next())
    while (step.region.hasChildren) step = checkNotNull(step.next())
    return Snapshot(
      parentAddress,
      Address.serialize(step.id),
      step.region,
      step.centerX to step.centerZ,
      step.distance,
      listOf(step.sdf(x, 8), step.sdf(x + 32, 8), step.sdf(x, 40)),
    )
  }
}
