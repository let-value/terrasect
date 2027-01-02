package terrasect.strategies

import java.nio.ByteBuffer
import kotlin.math.max
import terrasect.definition.Region
import terrasect.definition.RegionBuilder
import terrasect.definition.Strategy
import terrasect.definition.StrategySettings
import terrasect.generation.LocateStep
import terrasect.generation.TraversalStep
import terrasect.sdf.*

data class HexCellResult(
  var q: Int = 0,
  var r: Int = 0,
  var isGap: Boolean = false,
  var centerX: Int = 0,
  var centerZ: Int = 0,
)

class HexStrategy(
  override val id: Byte,
  val tiling: Boolean,
  val children: Region,
  val ringRegion: Region? = null,
  val rounding: Float = 0f,
) : Strategy {
  override val targets = listOfNotNull(children, ringRegion)
  override val tiled = true

  val cellSdfRef: ThreadLocal<HexCellSdf> = ThreadLocal.withInitial { HexCellSdf() }
  val gapSdfRef: ThreadLocal<HexGapSdf> = ThreadLocal.withInitial { HexGapSdf() }

  fun getCachedCell(step: TraversalStep, apothem: Float, gap: Float): HexCellResult {
    val skipCache = tiling || step.cache == null
    if (skipCache) {
      return getCell(step.qx, step.qz, apothem, gap)
    }

    val cache = step.cache!!
    val key = cache.getKey(step.id)
    return cache.hex.getOrCompute(key) { getCell(step.qx, step.qz, apothem, gap) }
  }

  override fun traverse(step: TraversalStep): TraversalStep {
    val apothem = areaToApothem(children.budget)
    val gap = if (ringRegion != null) areaToApothem(ringRegion.budget) else 0f

    val cell = getCachedCell(step, apothem, gap)

    writeId(step.id, cell)

    if (cell.isGap) {
      val sdf = gapSdfRef.get()
      sdf.centerX = cell.centerX
      sdf.centerZ = cell.centerZ
      sdf.apothem = apothem
      sdf.gap = gap
      sdf.rounding = rounding
      step.append(sdf)
    } else {
      val sdf = cellSdfRef.get()
      sdf.centerX = cell.centerX
      sdf.centerZ = cell.centerZ
      sdf.apothem = apothem
      sdf.rounding = rounding
      step.append(sdf)
    }

    val distance = step.sdf(step.x, step.z)
    step.distance = max(step.distance, distance)
    step.centerX = cell.centerX
    step.centerZ = cell.centerZ
    step.region = if (cell.isGap && ringRegion != null) ringRegion else children

    return step
  }

  override fun locate(step: LocateStep): LocateStep? {
    val apothem = areaToApothem(children.budget)
    val gap = if (ringRegion != null) areaToApothem(ringRegion.budget) else 0f
    val spacing = hexSpacing(apothem, gap)
    val cell = readId(step.id) ?: return null

    cell.centerX = hexCenterX(cell.q, cell.r, spacing)
    cell.centerZ = hexCenterZ(cell.r, spacing)

    if (cell.isGap) {
      val sdf = HexGapSdf()
      sdf.centerX = cell.centerX
      sdf.centerZ = cell.centerZ
      sdf.apothem = apothem
      sdf.gap = gap
      sdf.rounding = rounding
      step.append(sdf)
    } else {
      val sdf = HexCellSdf()
      sdf.centerX = cell.centerX
      sdf.centerZ = cell.centerZ
      sdf.apothem = apothem
      sdf.rounding = rounding
      step.append(sdf)
    }

    step.centerX = cell.centerX
    step.centerZ = cell.centerZ
    step.region = if (cell.isGap && ringRegion != null) ringRegion else children

    return step
  }

  override fun resolve(step: LocateStep, child: Region): LocateStep? {
    val isGap = ringRegion != null && child === ringRegion
    if (!isGap && child !== children) {
      return null
    }

    val apothem = areaToApothem(children.budget)
    val gap = if (ringRegion != null) areaToApothem(ringRegion.budget) else 0f
    val cell = getCell(step.centerX, step.centerZ, apothem, gap)
    cell.isGap = isGap

    val position = step.id.position()
    writeId(step.id, cell)
    step.id.position(position)
    step.ambiguous = true

    return locate(step)
  }

  fun writeId(buffer: ByteBuffer, cell: HexCellResult) {
    buffer.put(id)
    buffer.putInt(cell.q)
    buffer.putInt(cell.r)
    buffer.put(if (cell.isGap) 1.toByte() else 0.toByte())
  }

  fun readId(buffer: ByteBuffer): HexCellResult? {
    try {
      val strategyId = buffer.get()
      if (strategyId != id) {
        return null
      }

      val q = buffer.getInt()
      val r = buffer.getInt()
      val isGap = buffer.get() == 1.toByte()

      return HexCellResult(q, r, isGap)
    } catch (_: Exception) {
      return null
    }
  }

  companion object {

    fun getCell(x: Int, z: Int, apothem: Float, gap: Float = 0f): HexCellResult {
      val spacing = hexSpacing(apothem, gap)
      val axial = hexAxial(x, z, spacing)
      val q = hexQ(axial)
      val r = hexR(axial)
      val centerX = hexCenterX(q, r, spacing)
      val centerZ = hexCenterZ(r, spacing)

      val localX = x - centerX
      val localZ = z - centerZ

      val distance = hexDistance(localX, localZ, apothem)
      val isGap = gap > 0 && distance > 0.0

      val cell = HexCellResult()
      cell.q = q
      cell.r = r
      cell.isGap = isGap
      cell.centerX = centerX
      cell.centerZ = centerZ

      return cell
    }

    fun builder(ringRegionName: String? = null) = Builder(ringRegionName)
  }

  class Builder(var ringRegionName: String? = null) : StrategySettings {
    var tiling = true
    var rounding = 0f

    fun ringRegionName(ringRegionName: String?) = apply { this.ringRegionName = ringRegionName }

    fun tiling(value: Boolean = true) = apply { this.tiling = value }

    fun rounding(value: Float) = apply { this.rounding = value }

    override fun build(builder: RegionBuilder, children: Set<Region>): HexStrategy {
      val region =
        children.asSequence().filter { it.name != ringRegionName }.maxByOrNull { it.budget }
          ?: Region.empty("${builder.name}_center")
      val ringRegion = ringRegionName?.let { name ->
        children.firstOrNull { it.name == name } ?: builder.registry.buildTree(name)
      }
      return HexStrategy(builder.id, tiling, region, ringRegion, rounding)
    }
  }
}
