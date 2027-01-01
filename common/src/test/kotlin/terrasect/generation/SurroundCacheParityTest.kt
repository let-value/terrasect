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
    val step = checkNotNull(parent.next())
    check(!step.region.hasChildren)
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
