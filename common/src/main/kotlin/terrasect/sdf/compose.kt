package terrasect.sdf

import kotlin.math.max
import terrasect.utils.first
import terrasect.utils.second

object EmptySdf : Sdf2 {
  override fun invoke(x: Int, z: Int): Float = Float.NEGATIVE_INFINITY
}

internal fun interface CompositionLayer {
  fun sample(composition: SdfCompose, end: Int, x: Int, z: Int): Float
}

class SdfCompose : Sdf2 {
  private val layers = arrayOfNulls<Slot>(10)
  private var count = 0

  fun append(sdf: Sdf2) = append(sdf, emptyList(), emptyList())

  internal fun append(sdf: Sdf2, chain: List<DomainDecoration>, ops: List<LayerDecoration>) {
    val slot = next(chain, ops)
    slot.fixed.sdf = sdf
    slot.layer = slot.fixed
  }

  internal fun append(
    layer: CompositionLayer,
    chain: List<DomainDecoration> = emptyList(),
    ops: List<LayerDecoration> = emptyList(),
  ) {
    next(chain, ops).layer = layer
  }

  private fun next(chain: List<DomainDecoration>, ops: List<LayerDecoration>): Slot {
    val slot = layers[count] ?: Slot().also { layers[count] = it }
    slot.chain = chain
    slot.ops = ops
    count++
    return slot
  }

  fun reset() {
    for (i in 0 until count) layers[i]!!.reset()
    count = 0
  }

  // Locator layers hold fresh geometry. Copy their operation sequence before the step advances.
  internal fun snapshot(): Sdf2 =
    SdfCompose().also { copy ->
      for (i in 0 until count) {
        val slot = layers[i]!!
        val layer = slot.layer
        if (layer is Fixed) copy.append(layer.sdf, slot.chain, slot.ops)
        else copy.append(layer, slot.chain, slot.ops)
      }
    }

  override fun invoke(x: Int, z: Int): Float = evaluate(count, x, z)

  internal fun evaluate(end: Int, x: Int, z: Int): Float {
    var result = Float.NEGATIVE_INFINITY
    for (i in 0 until end) result = max(result, layers[i]!!.sample(this, i, x, z))
    return result
  }

  private class Fixed : CompositionLayer {
    var sdf: Sdf2 = EmptySdf

    override fun sample(composition: SdfCompose, end: Int, x: Int, z: Int): Float = sdf(x, z)
  }

  private class Slot {
    val fixed = Fixed()
    var layer: CompositionLayer = fixed
    var chain: List<DomainDecoration> = emptyList()
    var ops: List<LayerDecoration> = emptyList()

    fun reset() {
      fixed.sdf = EmptySdf
      layer = fixed
      chain = emptyList()
      ops = emptyList()
    }

    fun sample(composition: SdfCompose, end: Int, x: Int, z: Int): Float {
      if (chain.isEmpty() && ops.isEmpty()) return layer.sample(composition, end, x, z)
      val point = warpPoint(chain, x, z)
      val wx = point.first()
      val wz = point.second()
      var distance = layer.sample(composition, end, wx, wz)
      for (op in ops) distance = op.apply(distance, wx, wz)
      return distance
    }
  }
}
