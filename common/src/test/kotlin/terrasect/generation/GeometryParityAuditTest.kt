package terrasect.generation

import kotlin.math.abs
import org.junit.jupiter.api.Assertions.assertAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import terrasect.cache.RegionsCache
import terrasect.cache.hasher
import terrasect.definition.Region
import terrasect.definition.RegionRegistry
import terrasect.definition.Strategy
import terrasect.sdf.Decoration
import terrasect.sdf.Sdf2

class GeometryParityAuditTest {
  private val seed = 1234L

  @Test
  fun `non tiled hex geometry does not depend on first point in finite parent`() {
    checkHexCacheOrder(tiling = false)
  }

  @Test
  fun `tiled hex geometry does not depend on first point in finite parent`() {
    checkHexCacheOrder(tiling = true)
  }

  private fun checkHexCacheOrder(tiling: Boolean) {
    val registry = RegionRegistry()
    registry.region("root").strategy(Strategy.hex())
    registry.region("finite").parent("root").radius(320).strategy(Strategy.hex().tiling(tiling))
    registry.region("leaf").parent("finite").radius(70)
    val root = registry.buildTree("root")
    val points = listOf(0 to 0, 140 to 0)
    val prefixes = points.map { point ->
      val arrival = Traverser(seed, root).iterate(point.first, point.second).next()!!
      assertEquals("finite", arrival.region.name)
      assertTrue(arrival.distance < 0f, "fixture point outside finite parent: $point")
      Address.serialize(arrival.id)
    }
    assertEquals(prefixes[0], prefixes[1], "fixture requires one parent arrival address")
    val uncached = points.map { hexSnapshot(root, it, null) }
    assertTrue(
      uncached.all { it.distance < 0f },
      "fixture points must be inside uncached hex cells",
    )
    assertTrue(
      uncached[0].address != uncached[1].address,
      "fixture requires distinct uncached hex cells",
    )
    val abCache = RegionsCache(32)
    val baCache = RegionsCache(32)
    val ab = points.map { hexSnapshot(root, it, RegionsCache(32, abCache)) }
    val ba = points.reversed().map { hexSnapshot(root, it, RegionsCache(32, baCache)) }.reversed()
    println("hex tiling=$tiling points=$points prefixes=$prefixes uncached=$uncached AB=$ab BA=$ba")
    assertAll(
      { assertEquals(uncached, ab, "cache seeded A then B") },
      { assertEquals(uncached, ba, "cache seeded B then A") },
    )
  }

  private data class HexSnapshot(
    val address: String,
    val center: Pair<Int, Int>,
    val distance: Float,
  )

  private fun hexSnapshot(root: Region, point: Pair<Int, Int>, cache: RegionsCache?): HexSnapshot {
    val step = Traverser(seed, root).traverse(point.first, point.second, cache)
    return HexSnapshot(Address.serialize(step.id), step.centerX to step.centerZ, step.distance)
  }

  @Test
  fun `subdivision descendant geometry agrees across traversal and locate cache orders`() {
    val root = subdivisionTree()
    val point = interiorPoint(root)
    val probes =
      listOf(
        point,
        point.first + 32 to point.second,
        point.first - 32 to point.second,
        point.first to point.second + 32,
        point.first to point.second - 32,
      )
    val uncached = traversal(root, point, probes, null)
    check(uncached.name in listOf("innerA", "innerB") && uncached.distances.first() < -8f) {
      "inconclusive: uncached traversal does not own the selected interior point $point"
    }
    val uncachedLocation = location(root, uncached.address, probes, null)
    val traverseCache = RegionsCache(32)
    val traverseFirst = traversal(root, point, probes, RegionsCache(32, traverseCache))
    val locateSecond = location(root, uncached.address, probes, RegionsCache(32, traverseCache))
    val locateCache = RegionsCache(32)
    val locateFirst = location(root, uncached.address, probes, RegionsCache(32, locateCache))
    val traverseSecond = traversal(root, point, probes, RegionsCache(32, locateCache))
    println(
      "selected point=$point probes=$probes\n" +
        "uncached traversal=$uncached\n" +
        "uncached locate=$uncachedLocation\n" +
        "traversal first=$traverseFirst\n" +
        "locate after traversal=$locateSecond\n" +
        "locate first=$locateFirst\n" +
        "traversal after locate=$traverseSecond"
    )
    assertAll(
      { assertGeometry(uncached, uncachedLocation, "uncached locate", compareAddress = false) },
      { assertGeometry(uncached, traverseFirst, "traversal first") },
      { assertGeometry(uncached, locateSecond, "locate after traversal", compareAddress = false) },
      { assertGeometry(uncached, locateFirst, "locate first", compareAddress = false) },
      { assertGeometry(uncached, traverseSecond, "traversal after locate") },
    )
  }

  private fun subdivisionTree(): Region {
    val registry = RegionRegistry()
    registry.region("root").strategy(Strategy.hex())
    registry
      .region("finite")
      .parent("root")
      .radius(300)
      .strategy(Strategy.subdivision())
      .decoration(Decoration.shear(z = 0.8f))
    registry.region("plain").parent("finite").radius(180)
    registry
      .region("decorated")
      .parent("finite")
      .radius(120)
      .strategy(Strategy.subdivision())
      .decoration(Decoration.swirl(0.9f, 160f))
    registry.region("innerA").parent("decorated").radius(70)
    registry.region("innerB").parent("decorated").radius(60)
    return registry.buildTree("root")
  }

  private fun interiorPoint(root: Region): Pair<Int, Int> {
    val traverser = Traverser(seed, root)
    val arrival = traverser.iterate(0, 0).next()!!
    val prefix = List(arrival.id.position()) { arrival.id.get(it) }
    val cache = RegionsCache(32)
    var best: Pair<Int, Int>? = null
    var depth = -8f
    for (x in -144..144 step 24) {
      for (z in -144..144 step 24) {
        val step = traverser.traverse(x, z, cache)
        val sameParent =
          prefix.indices.all { it < step.id.position() && step.id.get(it) == prefix[it] }
        if (sameParent && step.region.name in listOf("innerA", "innerB") && step.distance < depth) {
          depth = step.distance
          best = x to z
        }
      }
    }
    return checkNotNull(best) {
      "inconclusive: no interior decorated subdivision descendant in fixture grid"
    }
  }

  private data class Geometry(
    val address: String,
    val name: String,
    val center: Pair<Int, Int>,
    val distances: List<Float>,
    val forcedSite: Pair<Int, Int>,
  )

  private fun traversal(
    root: Region,
    point: Pair<Int, Int>,
    probes: List<Pair<Int, Int>>,
    cache: RegionsCache?,
  ): Geometry {
    val step = Traverser(seed, root).traverse(point.first, point.second, cache)
    return geometry(
      Address.serialize(step.id),
      step.region,
      step.centerX to step.centerZ,
      step.sdf,
      probes,
    )
  }

  private fun location(
    root: Region,
    address: String,
    probes: List<Pair<Int, Int>>,
    cache: RegionsCache?,
  ): Geometry {
    val result =
      checkNotNull(Locator(seed, root).locate(address, cache)) {
        "could not locate traversal address $address"
      }
    return geometry(address, result.region, result.centerX to result.centerZ, result.sdf, probes)
  }

  private fun geometry(
    address: String,
    region: Region,
    center: Pair<Int, Int>,
    sdf: Sdf2,
    probes: List<Pair<Int, Int>>,
  ): Geometry {
    val bytes = Address.deserialize(address)
    val planSeed = hasher.hashLong(hasher.hashBytes(bytes, 0, bytes.limit()) xor seed)
    val distances = probes.map { sdf(it.first, it.second) }
    val site =
      buildForcedPlan(planSeed, sdf, longArrayOf(900), center.first, center.second).sites.single()
    return Geometry(address, region.name, center, distances, site.blockX to site.blockZ)
  }

  private fun assertGeometry(
    expected: Geometry,
    actual: Geometry,
    label: String,
    compareAddress: Boolean = true,
  ) {
    // Location rows retain the input address, not an independently observed address.
    if (compareAddress) assertEquals(expected.address, actual.address, "$label address")
    assertEquals(expected.name, actual.name, "$label region")
    assertTrue(
      expected.distances.zip(actual.distances).all { (a, b) -> abs(a - b) < 1e-4f },
      "$label descendant SDF differs: expected=$expected actual=$actual",
    )
    assertEquals(
      expected.forcedSite,
      actual.forcedSite,
      "$label deterministic forced site: $expected / $actual",
    )
  }
}
