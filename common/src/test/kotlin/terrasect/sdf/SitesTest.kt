package terrasect.sdf

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private const val SEED = 1234L

class SitesTest {

  @Test
  fun `should place sites when sdf has no interior`() {
    val sdf: Sdf2 = { _, _ -> 1f }
    val bounds = estimateBounds(sdf)
    val budgets = longArrayOf(500, 200, 100)

    val sites = getSites(SEED, sdf, bounds, budgets)

    assertEquals(budgets.size, sites.size)
    assertTrue(sites.all { it.x in bounds.minX until bounds.maxX })
    assertTrue(sites.all { it.z in bounds.minZ until bounds.maxZ })
  }
}
