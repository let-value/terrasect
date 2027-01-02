package terrasect.definition

class RegionRegistry {
  val drafts = mutableMapOf<String, RegionBuilder>()
  val dimensionRoots = mutableMapOf<String, String>()
  private var sequence: Byte = Byte.MIN_VALUE

  fun region(name: String) = drafts.getOrPut(name) { RegionBuilder(nextStrategyId(), this, name) }

  fun setRoot(dimensionId: String, name: String) = dimensionRoots.set(dimensionId, name)

  fun getRoot(dimensionId: String): String? = dimensionRoots[dimensionId]

  private val visiting = mutableSetOf<String>()

  fun buildTree(name: String, parent: RegionBuilder? = null): Region {
    val draft = drafts[name] ?: return Region.empty(name)

    if (!visiting.add(name)) {
      return Region.empty(name)
    }

    try {
      val builder = draft.copy()
      builder.applyArchetype()
      if (parent !== null) {
        builder.inheritParent(parent)
      }

      val children = draft.children.map { childName -> buildTree(childName, builder) }.toSet()

      val definition = builder.build(children)
      val strategy = definition.strategy.build(builder, children)
      val activeChildren =
        if (children.isEmpty()) children
        else (children.filter { it in strategy.targets } + strategy.targets).toSet()

      return Region(
        name = definition.name,
        budget = definition.budget,
        children = activeChildren,
        strategy = strategy,
        decorations = definition.decorations,
        originAnchor = definition.originAnchor,
        climate = definition.climate,
        height = definition.height,
        noise = definition.noise,
        biomes = definition.biomes,
        structures = definition.structures,
        mobs = definition.mobs,
        loot = definition.loot,
      )
    } finally {
      visiting.remove(name)
    }
  }

  fun resolveDraft(name: String): RegionBuilder {
    val path = linkedSetOf<String>()
    val builders = mutableListOf<RegionBuilder>()
    var current: String? = name
    while (current != null) {
      check(path.add(current)) {
        "Region parent cycle: ${(path.toList() + current).joinToString(" -> ")}"
      }
      val draft = drafts[current]
      if (draft == null) {
        builders.add(RegionBuilder(nextStrategyId(), this, current))
        break
      }
      builders.add(draft.copy())
      current = draft.parent
    }
    var resolved = builders.last()
    for (index in builders.lastIndex - 1 downTo 0) {
      resolved = builders[index].inheritParent(resolved)
    }
    return resolved
  }

  fun build(name: String): Region {
    val draft = resolveDraft(name)

    return buildTree(name, draft)
  }

  private fun nextStrategyId(): Byte {
    if (sequence >= Byte.MAX_VALUE) {
      error("Too many regions with strategies registered. Max supported is 256.")
    }

    return sequence++
  }
}
