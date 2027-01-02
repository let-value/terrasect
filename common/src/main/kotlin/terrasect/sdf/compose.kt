package terrasect.sdf

import kotlin.math.max

object EmptySdf : Sdf2 {
  override fun invoke(x: Int, z: Int): Float = Float.NEGATIVE_INFINITY
}

class SdfCompose : Sdf2 {
  val layers = Array<Sdf2>(10) { EmptySdf }
  var count = 0
  private val prefixes = arrayOfNulls<Sdf2>(layers.size)

  fun append(sdf: Sdf2) {
    layers[count++] = sdf
  }

  fun reset() {
    for (i in 0..count) {
      layers[i] = EmptySdf
    }
    count = 0
  }

  override fun invoke(x: Int, z: Int): Float {
    var result = Float.NEGATIVE_INFINITY
    for (i in 0..count) {
      val value = layers[i](x, z)
      result = max(result, value)
    }
    return result
  }

  // Borrow the current prefix until this composition resets; later appends remain outside it.
  internal fun borrowPrefix(): Sdf2 {
    val end = count
    return prefixes[end] ?: object : Sdf2 {
      override fun invoke(x: Int, z: Int): Float {
        var result = Float.NEGATIVE_INFINITY
        for (i in 0 until end) {
          result = max(result, layers[i](x, z))
        }
        return result
      }
    }.also { prefixes[end] = it }
  }

  fun bake(): Sdf2 {
    val layers = this.layers.copyOfRange(0, count + 1)
    return object : Sdf2 {
      override fun invoke(x: Int, z: Int): Float {
        var result = Float.NEGATIVE_INFINITY
        for (sdf in layers) {
          val value = sdf(x, z)
          result = max(result, value)
        }
        return result
      }
    }
  }
}
