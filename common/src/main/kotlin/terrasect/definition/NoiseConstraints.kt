package terrasect.definition

import terrasect.helpers.NoiseTransform

internal fun noiseSelectorCandidates(key: String): Sequence<String> {
  val path = key.substringAfter(':')
  return sequenceOf(key, path, path.substringAfterLast('/')).distinct()
}

class NoiseConstraints(
  val noises: Map<String, NoiseTransform>,
  val densityFunctions: Map<String, NoiseTransform>,
  val blendWidth: Float = DEFAULT_BLEND_WIDTH,
) {
  companion object {
    const val DEFAULT_BLEND_WIDTH: Float = 32f

    fun builder() = Builder()
  }

  fun hasAnyConstraints(): Boolean = noises.isNotEmpty() || densityFunctions.isNotEmpty()

  fun resolveTransform(key: String): NoiseTransform? =
    noiseSelectorCandidates(key).firstNotNullOfOrNull { densityFunctions[it] ?: noises[it] }

  class Builder {
    private val noises = mutableMapOf<String, NoiseTransform>()
    private val densityFunctions = mutableMapOf<String, NoiseTransform>()
    private var blendWidth: Float = DEFAULT_BLEND_WIDTH
    private var blendWidthExplicit: Boolean = false

    val hasExplicitBlendWidth: Boolean
      get() = blendWidthExplicit

    fun noise(name: String, transform: NoiseTransform) = apply { noises[name] = transform }

    fun noise(name: String, consumer: (NoiseTransform.Builder) -> Unit) = apply {
      val transform = NoiseTransform.builder().apply(consumer).build()
      noises[name] = transform
    }

    fun densityFunction(name: String, transform: NoiseTransform) = apply {
      densityFunctions[name] = transform
    }

    fun densityFunction(name: String, consumer: (NoiseTransform.Builder) -> Unit) = apply {
      val transform = NoiseTransform.builder().apply(consumer).build()
      densityFunctions[name] = transform
    }

    fun blendWidth(width: Float) = apply {
      this.blendWidth = width
      this.blendWidthExplicit = true
    }

    internal fun copyBlendWidthFrom(other: Builder) {
      blendWidth = other.blendWidth
      blendWidthExplicit = other.blendWidthExplicit
    }

    fun inheritParent(parent: Builder) = apply {
      // Preserve local exact selectors without dropping ties within the inherited layer.
      val localKeys = noises.keys + densityFunctions.keys
      for ((name, transform) in parent.noises) {
        if (name !in localKeys) this.noises[name] = transform
      }
      for ((name, transform) in parent.densityFunctions) {
        if (name !in localKeys) this.densityFunctions[name] = transform
      }
      if (!blendWidthExplicit) {
        this.blendWidth = parent.blendWidth
      }
    }

    fun build(): NoiseConstraints {
      return NoiseConstraints(noises.toMap(), densityFunctions.toMap(), blendWidth)
    }
  }
}
