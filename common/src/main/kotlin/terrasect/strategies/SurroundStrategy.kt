package terrasect.strategies

import java.nio.ByteBuffer
import kotlin.math.max
import terrasect.cache.RegionsCache
import terrasect.definition.Region
import terrasect.definition.RegionBuilder
import terrasect.definition.Strategy
import terrasect.definition.StrategySettings
import terrasect.generation.LocateStep
import terrasect.generation.TraversalStep
import terrasect.sdf.*

data class SurroundOriginResult(
  val centerX: Int,
  val centerZ: Int,
  val isCenter: Boolean = false,
  val isSelf: Boolean = false,
)

class SurroundStrategy(
  override val id: Byte,
  val center: Region,
  val surround: Region,
  val scale: Float,
  val smoothing: Float,
) : Strategy {
  override val targets = listOf(center, surround)

  private val layerRef: ThreadLocal<SurroundLayer> = ThreadLocal.withInitial { SurroundLayer() }

  fun getCachedOrigin(
    id: ByteBuffer,
    parentSdf: Sdf2,
    cache: RegionsCache?,
    originX: Int = 0,
    originZ: Int = 0,
  ): SurroundOriginResult {
    if (cache == null) {
      return getOrigin(parentSdf, originX, originZ)
    }

    val key = cache.getKey(id)
    return cache.surround.getOrCompute(key) { getOrigin(parentSdf, originX, originZ) }
  }

  override fun traverse(step: TraversalStep): TraversalStep {
    val origin = getCachedOrigin(step.id, step.sdf, step.cache, step.centerX, step.centerZ)
    val isCenter =
      surroundDistance(
        step.qx,
        step.qz,
        step.sdf,
        origin.centerX,
        origin.centerZ,
        scale,
        smoothing,
      ) <= 0.0

    writeId(step.id, origin, isCenter)

    step.append(configure(layerRef.get(), origin, isCenter))

    val distance = step.sdf(step.x, step.z)
    step.distance = max(step.distance, distance)

    step.centerX = origin.centerX
    step.centerZ = origin.centerZ
    step.region = if (isCenter) center else surround

    return step
  }

  override fun locate(step: LocateStep): LocateStep? {
    val origin = readId(step.id) ?: return null
    if (origin.isSelf) {
      return step
    }
    step.append(configure(SurroundLayer(), origin, origin.isCenter))

    step.centerX = origin.centerX
    step.centerZ = origin.centerZ
    step.region = if (origin.isCenter) center else surround

    return step
  }

  private fun configure(
    layer: SurroundLayer,
    origin: SurroundOriginResult,
    isCenter: Boolean,
  ): SurroundLayer {
    layer.centerX = origin.centerX
    layer.centerZ = origin.centerZ
    layer.scale = scale
    layer.smoothing = smoothing
    layer.isCenter = isCenter
    return layer
  }

  override fun resolve(step: LocateStep, child: Region): LocateStep? {
    val isCenter = child === center
    if (!isCenter && child !== surround) {
      return null
    }

    val origin = getCachedOrigin(step.id, step.sdf, step.cache, step.centerX, step.centerZ)
    val position = step.id.position()
    writeId(step.id, origin, isCenter)
    step.id.position(position)

    return locate(step)
  }

  override fun writeSelf(step: LocateStep, buffer: ByteBuffer) {
    buffer.put(id)
    buffer.putInt(0)
    buffer.putInt(0)
    buffer.put(SELF_MARKER)
  }

  fun writeId(buffer: ByteBuffer, origin: SurroundOriginResult, isCenter: Boolean) {
    buffer.put(id)
    buffer.putInt(origin.centerX)
    buffer.putInt(origin.centerZ)
    buffer.put(if (isCenter) 0.toByte() else 1.toByte())
  }

  fun readId(buffer: ByteBuffer): SurroundOriginResult? {
    try {
      val strategyId = buffer.get()
      if (strategyId != id) {
        return null
      }

      val centerX = buffer.getInt()
      val centerZ = buffer.getInt()
      val marker = buffer.get()

      return SurroundOriginResult(
        centerX,
        centerZ,
        isCenter = marker == 0.toByte(),
        isSelf = marker == SELF_MARKER,
      )
    } catch (_: Exception) {
      return null
    }
  }

  companion object {
    private const val SELF_MARKER: Byte = 2

    fun getOrigin(parentSdf: Sdf2, originX: Int = 0, originZ: Int = 0): SurroundOriginResult {
      val bounds = estimateBounds(parentSdf, originX, originZ)
      val centerX = (bounds.minX + bounds.maxX) / 2
      val centerZ = (bounds.minZ + bounds.maxZ) / 2

      return SurroundOriginResult(centerX, centerZ)
    }

    fun builder(surroundRegionName: String) = Builder(surroundRegionName)
  }

  class Builder(val surroundRegionName: String) : StrategySettings {

    override fun build(builder: RegionBuilder, children: Set<Region>): SurroundStrategy {
      val center =
        children.find { it.name != surroundRegionName }
          ?: Region.empty("${surroundRegionName}_center")

      val surround =
        children.firstOrNull { it.name == surroundRegionName }
          ?: builder.registry.buildTree(surroundRegionName)

      val smoothing = -15f

      val scale = surroundScale(center.budget, center.budget + surround.budget)

      return SurroundStrategy(builder.id, center, surround, scale, smoothing)
    }
  }
}
