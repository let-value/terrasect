package terrasect.definition

class HeightConstraints(val minY: Int, val maxY: Int? = null) {

  companion object {
    fun builder(): Builder = Builder()
  }

  class Builder {
    private var constraints: HeightConstraints? = null

    fun range(minY: Int, maxY: Int) = apply {
      constraints = HeightConstraints(minOf(minY, maxY), maxOf(minY, maxY))
    }

    fun exact(minY: Int) = apply {
      constraints = HeightConstraints(minY)
    }

    fun inheritParent(parent: Builder) = apply {
      if (constraints == null) constraints = parent.constraints
    }

    fun build(): HeightConstraints {
      return constraints ?: HeightConstraints(0)
    }

    internal fun buildOrNull(): HeightConstraints? = constraints
  }
}
