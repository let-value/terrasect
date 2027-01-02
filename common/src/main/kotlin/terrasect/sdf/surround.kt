package terrasect.sdf

import kotlin.math.max
import kotlin.math.sqrt

inline fun surroundDistance(
  x: Int,
  z: Int,
  parentSdf: Sdf2,
  centerX: Int,
  centerZ: Int,
  scale: Float,
  smoothing: Float = 0f,
): Float {
  val scaledX = centerX + (x - centerX) / scale
  val scaledZ = centerZ + (z - centerZ) / scale

  val dist = parentSdf(scaledX.toInt(), scaledZ.toInt()) * scale

  return dist - smoothing
}

internal class SurroundLayer : CompositionLayer {
  var centerX = 0
  var centerZ = 0
  var scale = 0f
  var smoothing = 0f
  var isCenter = false

  override fun sample(composition: SdfCompose, end: Int, x: Int, z: Int): Float {
    fun at(scale: Float, smoothing: Float) =
      surroundDistance(
        x,
        z,
        { a, b -> composition.evaluate(end, a, b) },
        centerX,
        centerZ,
        scale,
        smoothing,
      )
    return if (isCenter) at(scale, smoothing) else max(at(1f, 0f), -at(scale, smoothing))
  }
}

fun surroundScale(centerBudget: Long, totalBudget: Long): Float {
  if (totalBudget <= 0) {
    return 1f
  }
  val centerFraction = (centerBudget.toDouble() / totalBudget.toDouble()).coerceIn(0.0, 1.0)
  return sqrt(centerFraction).coerceAtLeast(1e-6).toFloat()
}
