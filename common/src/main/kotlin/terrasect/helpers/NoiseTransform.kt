package terrasect.helpers

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

internal data class Bounds(@JvmField val min: Double, @JvmField val max: Double) {
  fun union(other: Bounds) = Bounds(min(min, other.min), max(max, other.max))

  companion object {
    val FULL = Bounds(Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY)

    fun ordered(a: Double, b: Double): Bounds =
      if (a.isNaN() || b.isNaN()) FULL else Bounds(min(a, b), max(a, b))
  }
}

class NoiseTransform(val operations: List<Operation>) {
  private val ops: Array<Operation> = operations.toTypedArray()

  companion object {
    fun builder() = Builder()
  }

  fun interface Operation {
    fun apply(value: Double): Double
  }

  class Clamp(val min: Double, val max: Double) : Operation {
    override fun apply(value: Double): Double = value.coerceIn(min, max)
  }

  class Add(val value: Double) : Operation {
    override fun apply(value: Double): Double = value + this.value
  }

  class Multiply(val factor: Double) : Operation {
    override fun apply(value: Double): Double = value * factor
  }

  class Remap(
    val inputMin: Double,
    val inputMax: Double,
    val outputMin: Double,
    val outputMax: Double,
  ) : Operation {
    private val degenerate = inputMax == inputMin
    private val invRange = if (degenerate) 0.0 else 1.0 / (inputMax - inputMin)
    private val outputSpan = outputMax - outputMin

    override fun apply(value: Double): Double {
      val t = if (degenerate) 0.5 else ((value - inputMin) * invRange).coerceIn(0.0, 1.0)
      return outputMin + t * outputSpan
    }
  }

  class Map(val type: MapType) : Operation {
    override fun apply(value: Double): Double =
      when (type) {
        MapType.ABS -> abs(value)
        MapType.SQUARE -> value * value
        MapType.CUBE -> value * value * value
        MapType.HALF_NEGATIVE -> if (value > 0.0) value else value * 0.5
        MapType.QUARTER_NEGATIVE -> if (value > 0.0) value else value * 0.25
        MapType.INVERT -> 1.0 / value
        MapType.SQUEEZE -> {
          val clamped = value.coerceIn(-1.0, 1.0)
          clamped / 2.0 - clamped * clamped * clamped / 24.0
        }
      }
  }

  enum class MapType {
    ABS,
    SQUARE,
    CUBE,
    HALF_NEGATIVE,
    QUARTER_NEGATIVE,
    INVERT,
    SQUEEZE,
  }

  internal fun bounds(input: Bounds): Bounds {
    var result = input
    for (op in ops) {
      result =
        when (op) {
          is Clamp,
          is Add,
          is Multiply,
          is Remap -> Bounds.ordered(op.apply(result.min), op.apply(result.max))
          is Map ->
            when (op.type) {
              MapType.ABS,
              MapType.SQUARE -> {
                val ends = Bounds.ordered(op.apply(result.min), op.apply(result.max))
                if (result.min <= 0.0 && result.max >= 0.0) Bounds(0.0, ends.max) else ends
              }
              MapType.INVERT ->
                if (result.min <= 0.0 && result.max >= 0.0) Bounds.FULL
                else Bounds.ordered(op.apply(result.min), op.apply(result.max))
              MapType.SQUEEZE -> Bounds(-0.5, 0.5)
              else -> Bounds.ordered(op.apply(result.min), op.apply(result.max))
            }
          else -> Bounds.FULL
        }
    }
    return result
  }

  fun isEmpty(): Boolean = operations.isEmpty()

  fun apply(value: Double): Double {
    var out = value
    var i = 0
    while (i < ops.size) {
      out = ops[i].apply(out)
      i++
    }
    return out
  }

  class Builder {
    private val operations = mutableListOf<Operation>()

    fun clamp(min: Double, max: Double) = apply { operations.add(Clamp(min, max)) }

    fun add(value: Double) = apply { operations.add(Add(value)) }

    fun multiply(factor: Double) = apply { operations.add(Multiply(factor)) }

    fun remap(inputMin: Double, inputMax: Double, outputMin: Double, outputMax: Double) = apply {
      operations.add(Remap(inputMin, inputMax, outputMin, outputMax))
    }

    fun map(type: MapType) = apply { operations.add(Map(type)) }

    fun abs() = apply { operations.add(Map(MapType.ABS)) }

    fun square() = apply { operations.add(Map(MapType.SQUARE)) }

    fun cube() = apply { operations.add(Map(MapType.CUBE)) }

    fun halfNegative() = apply { operations.add(Map(MapType.HALF_NEGATIVE)) }

    fun quarterNegative() = apply { operations.add(Map(MapType.QUARTER_NEGATIVE)) }

    fun invert() = apply { operations.add(Map(MapType.INVERT)) }

    fun squeeze() = apply { operations.add(Map(MapType.SQUEEZE)) }

    fun build(): NoiseTransform {
      return NoiseTransform(operations)
    }
  }
}
