package terrasect.helpers

import java.util.IdentityHashMap
import net.minecraft.SharedConstants
import net.minecraft.server.Bootstrap
import net.minecraft.world.level.levelgen.DensityFunction
import net.minecraft.world.level.levelgen.DensityFunctions
import org.junit.jupiter.api.Assertions.assertAll
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import terrasect.definition.Region
import terrasect.generation.ChunkContext
import terrasect.lookup.NoiseBinding
import terrasect.lookup.ResolvedNoise
import terrasect.testing.MutablePointContext

class ChunkDensityFunctionBoundsTest {
  @Test
  fun `vanilla min evaluates transformed density below wrapped minimum`() {
    SharedConstants.tryDetectVersion()
    Bootstrap.bootStrap()
    val region = Region.empty("test")
    val chunk =
      ChunkContext().apply {
        width = 2
        height = 1
        regions = arrayOf(region, region)
        distances = floatArrayOf(-1f, 0f)
      }
    val binding =
      NoiseBinding(
        "test",
        IdentityHashMap<Region, ResolvedNoise>().apply {
          put(region, ResolvedNoise(NoiseTransform.builder().add(-2.0).build(), 0f))
        },
      )
    val transformed = ChunkDensityFunction(DensityFunctions.constant(1.0), binding, chunk, 1)
    val graph = DensityFunctions.min(DensityFunctions.constant(0.0), transformed)
    val point = MutablePointContext()
    val provider =
      object : DensityFunction.ContextProvider {
        override fun forIndex(index: Int): DensityFunction.FunctionContext {
          point.set(index, 0, 0)
          return point
        }

        override fun fillAllDirectly(values: DoubleArray, function: DensityFunction) {
          for (index in values.indices) values[index] = function.compute(forIndex(index))
        }
      }
    val values = DoubleArray(2)
    graph.fillArray(values, provider)

    assertAll(
      { assertEquals(-1.0, transformed.compute(provider.forIndex(0))) },
      { assertEquals(1.0, transformed.compute(provider.forIndex(1))) },
      { assertEquals(0.0, graph.compute(provider.forIndex(1))) },
      { assertEquals(-1.0, graph.compute(provider.forIndex(0))) },
      { assertArrayEquals(doubleArrayOf(-1.0, 0.0), values) },
    )
  }

  @Test
  fun `vanilla max evaluates transformed density above wrapped maximum`() {
    SharedConstants.tryDetectVersion()
    Bootstrap.bootStrap()
    val region = Region.empty("max")
    val chunk =
      ChunkContext().apply {
        width = 2
        height = 1
        regions = arrayOf(region, region)
        distances = floatArrayOf(-1f, 0f)
      }
    val binding =
      NoiseBinding(
        "test",
        IdentityHashMap<Region, ResolvedNoise>().apply {
          put(region, ResolvedNoise(NoiseTransform.builder().add(2.0).build(), 0f))
        },
      )
    val transformed = ChunkDensityFunction(DensityFunctions.constant(-1.0), binding, chunk, 1)
    val graph = DensityFunctions.max(DensityFunctions.constant(0.0), transformed)
    val point = MutablePointContext()
    val provider =
      object : DensityFunction.ContextProvider {
        override fun forIndex(index: Int): DensityFunction.FunctionContext {
          point.set(index, 0, 0)
          return point
        }

        override fun fillAllDirectly(values: DoubleArray, function: DensityFunction) {
          for (index in values.indices) values[index] = function.compute(forIndex(index))
        }
      }
    val values = DoubleArray(2)
    graph.fillArray(values, provider)
    assertAll(
      { assertEquals(1.0, transformed.compute(provider.forIndex(0))) },
      { assertEquals(-1.0, transformed.compute(provider.forIndex(1))) },
      { assertEquals(1.0, graph.compute(provider.forIndex(0))) },
      { assertEquals(0.0, graph.compute(provider.forIndex(1))) },
      { assertArrayEquals(doubleArrayOf(1.0, 0.0), values) },
    )
  }

  @Test
  fun `mixed regions and strengths remain within bounds`() {
    SharedConstants.tryDetectVersion()
    Bootstrap.bootStrap()
    val first = Region.empty("first")
    val second = Region.empty("second")
    val untouched = Region.empty("untouched")
    val chunk =
      ChunkContext().apply {
        width = 5
        height = 1
        regions = arrayOf(first, first, first, second, untouched)
        distances = floatArrayOf(-2f, -0.5f, 0f, -2f, -2f)
      }
    val binding =
      NoiseBinding(
        "test",
        IdentityHashMap<Region, ResolvedNoise>().apply {
          put(first, ResolvedNoise(NoiseTransform.builder().add(4.0).build(), 1f))
          put(second, ResolvedNoise(NoiseTransform.builder().multiply(-3.0).build(), 1f))
        },
      )
    val density = ChunkDensityFunction(DensityFunctions.constant(1.0), binding, chunk, 1)
    val point = MutablePointContext()
    val provider =
      object : DensityFunction.ContextProvider {
        override fun forIndex(index: Int): DensityFunction.FunctionContext {
          point.set(index, 0, 0)
          return point
        }

        override fun fillAllDirectly(values: DoubleArray, function: DensityFunction) {
          for (index in values.indices) values[index] = function.compute(forIndex(index))
        }
      }
    val values = DoubleArray(5)
    density.fillArray(values, provider)
    for (index in values.indices) {
      assertEquals(density.compute(provider.forIndex(index)), values[index])
      assertTrue(values[index] >= density.minValue() && values[index] <= density.maxValue())
    }
    assertEquals(5.0, values[0])
    assertTrue(values[1] > 1.0 && values[1] < 5.0)
    assertEquals(1.0, values[2])
    assertEquals(-3.0, values[3])
    assertEquals(1.0, values[4])
  }

  @Test
  fun `transform chains conservatively enclose samples`() {
    fun check(transform: NoiseTransform, input: Bounds, samples: List<Double>) {
      val bounds = transform.bounds(input)
      assertTrue(!bounds.min.isNaN() && !bounds.max.isNaN() && bounds.min <= bounds.max)
      for (sample in samples) {
        val value = transform.apply(sample)
        assertTrue(value.isNaN() || value >= bounds.min && value <= bounds.max)
      }
    }
    val acrossZero = Bounds(-2.0, 3.0)
    val samples = listOf(-2.0, -1.0, 0.0, 1.0, 3.0)
    check(NoiseTransform.builder().multiply(-2.0).abs().build(), acrossZero, samples)
    check(NoiseTransform.builder().multiply(-2.0).square().build(), acrossZero, samples)
    check(NoiseTransform.builder().remap(-2.0, 3.0, 4.0, -4.0).build(), acrossZero, samples)
    check(NoiseTransform.builder().remap(3.0, -2.0, -4.0, 4.0).build(), acrossZero, samples)
    check(NoiseTransform.builder().remap(1.0, 1.0, -4.0, 4.0).build(), acrossZero, samples)
    check(NoiseTransform.builder().invert().build(), Bounds(1.0, 3.0), listOf(1.0, 2.0, 3.0))
    val inverse = NoiseTransform.builder().invert().clamp(-2.0, 2.0).build()
    check(inverse, acrossZero, samples)
    assertEquals(Bounds(-2.0, 2.0), inverse.bounds(acrossZero))
    assertEquals(Bounds(-2.0, 2.0), inverse.bounds(Bounds(0.0, 3.0)))
    check(NoiseTransform.builder().squeeze().multiply(-2.0).build(), acrossZero, samples)
    val opaque =
      NoiseTransform(
        listOf(NoiseTransform.Operation { 4.0 - it * it }, NoiseTransform.Clamp(-1.0, 2.0))
      )
    check(opaque, acrossZero, samples)
    assertEquals(Bounds(-1.0, 2.0), opaque.bounds(acrossZero))
  }

  @Test
  fun `partial blend retains finite maximum bound`() {
    SharedConstants.tryDetectVersion()
    Bootstrap.bootStrap()
    val region = Region.empty("finite")
    val binding =
      NoiseBinding(
        "test",
        IdentityHashMap<Region, ResolvedNoise>().apply {
          put(region, ResolvedNoise(NoiseTransform.builder().add(Double.MAX_VALUE).build(), 1f))
        },
      )
    val density = ChunkDensityFunction(DensityFunctions.constant(0.0), binding, ChunkContext(), 1)
    assertEquals(Double.MAX_VALUE, density.maxValue())
  }

  @Test
  fun `partial blend bounds cover subtraction overflow`() {
    val region = Region.empty("overflow")
    val binding =
      NoiseBinding(
        "test",
        IdentityHashMap<Region, ResolvedNoise>().apply {
          put(region, ResolvedNoise(NoiseTransform.builder().multiply(-1.0).build(), 1f))
        },
      )
    val bounds = binding.bounds(Bounds(Double.MAX_VALUE, Double.MAX_VALUE))
    assertEquals(Double.NEGATIVE_INFINITY, bounds.min)
    assertTrue(!bounds.max.isNaN())
    val transformed = NoiseTransform.builder().add(Double.POSITIVE_INFINITY).build()
    assertEquals(Double.POSITIVE_INFINITY, transformed.apply(1.0))
    assertEquals(Double.POSITIVE_INFINITY, transformed.bounds(Bounds(1.0, 1.0)).max)
  }
}
