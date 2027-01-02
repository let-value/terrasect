package terrasect.lookup

import java.util.IdentityHashMap
import terrasect.definition.NoiseConstraints
import terrasect.definition.Region
import terrasect.definition.noiseSelectorCandidates
import terrasect.handler.NoiseLogger
import terrasect.helpers.Bounds
import terrasect.helpers.NoiseTransform

private val log = NoiseLogger.registry

class ResolvedNoise(@JvmField val transform: NoiseTransform, @JvmField val blendWidth: Float)

class NoiseBinding(
  private val selector: String,
  private val table: IdentityHashMap<Region, ResolvedNoise>,
) {
  internal fun includesSelector(key: String): Boolean = key in noiseSelectorCandidates(selector)

  fun get(region: Region): ResolvedNoise? = table[region]

  @JvmName("bounds")
  internal fun bounds(input: Bounds): Bounds {
    var result = input
    for (resolved in table.values) {
      val transformed = resolved.transform.bounds(input)
      result = result.union(transformed)
      if (resolved.blendWidth <= 0f) continue
      val difference = Bounds.ordered(transformed.min - input.max, transformed.max - input.min)
      val blended =
        Bounds.ordered(
          input.min + minOf(0.0, difference.min),
          input.max + maxOf(0.0, difference.max),
        )
      result = result.union(blended)
    }
    return result
  }
}

class CompiledNoiseRegistry
private constructor(private val constraints: IdentityHashMap<Region, NoiseConstraints>) {
  fun get(region: Region): NoiseConstraints? = constraints[region]

  fun isEmpty(): Boolean = constraints.isEmpty()

  fun size(): Int = constraints.size

  fun bind(key: String): NoiseBinding? {
    val table = IdentityHashMap<Region, ResolvedNoise>()
    for ((region, noise) in constraints) {
      val transform = noise.resolveTransform(key) ?: continue
      table[region] = ResolvedNoise(transform, noise.blendWidth)
    }
    return if (table.isEmpty()) null else NoiseBinding(key, table)
  }

  companion object {
    fun build(root: Region): CompiledNoiseRegistry? {
      val map = IdentityHashMap<Region, NoiseConstraints>()
      collectRecursively(root, map)
      return if (map.isEmpty()) {
        log.debug { "build: no noise-constrained regions found under root=${root.name}" }
        null
      } else {
        log.debug {
          "build: ${map.size} noise-constrained region(s) under root=${root.name}: ${map.keys.joinToString { it.name }}"
        }
        CompiledNoiseRegistry(map)
      }
    }

    private fun collectRecursively(
      region: Region,
      map: IdentityHashMap<Region, NoiseConstraints>,
    ) {
      if (!map.containsKey(region)) {
        val noise = region.noise
        if (noise != null && noise.hasAnyConstraints()) {
          map[region] = noise
          log.debug {
            "collected region=${region.name} densityFunctions=[${noise.densityFunctions.keys.joinToString()}] noises=[${noise.noises.keys.joinToString()}] blendWidth=${noise.blendWidth}"
          }
        }
      }
      for (child in region.children) {
        collectRecursively(child, map)
      }
    }
  }
}
