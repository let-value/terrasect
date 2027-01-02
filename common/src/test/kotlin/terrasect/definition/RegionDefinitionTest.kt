package terrasect.definition

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import terrasect.generation.Address
import terrasect.generation.Locator
import terrasect.generation.Traverser
import terrasect.lookup.CompiledNoiseRegistry
import terrasect.strategies.HexStrategy
import terrasect.strategies.VoronoiStrategy

class RegionDefinitionTest {
  val registry = RegionRegistry()

  @Test
  fun `designer can define a focused region without extra constraints`() {
    val region =
      registry
        .region("whispering_pines")
        .climate {
          temperature(-300, 200)
          humidity(600)
          precipitation("snow")
        }
        .height { range(80, 160) }
        .biomes {
          allowTags("coniferous", "taiga")
          blockNames("minecraft:swamp")
        }
        .strategy(HexStrategy.builder("whispering_pines_ring"))
        .build()

    assertAll(
      { assertNotNull(region.climate) },
      { assertEquals(-300, region.climate!!.temperature!!.min) },
      { assertEquals(200, region.climate!!.temperature!!.max) },
      { assertEquals(600, region.climate!!.humidity!!.min) },
      { assertEquals(600, region.climate!!.humidity!!.max) },
      { assertEquals("snow", region.climate!!.precipitation) },
      { assertEquals(80, region.height!!.minY) },
      { assertEquals(160, region.height!!.maxY) },
      { assertEquals(setOf("coniferous", "taiga"), region.biomes!!.allowedTags) },
      { assertEquals(setOf("minecraft:swamp"), region.biomes!!.blockedNames) },
      { assertNull(region.noise) },
      { assertNull(region.structures) },
      { assertNull(region.mobs) },
      { assertTrue(region.strategy is HexStrategy.Builder) },
      {
        assertEquals(
          "whispering_pines_ring",
          (region.strategy as HexStrategy.Builder).ringRegionName,
        )
      },
    )
  }

  @Test
  fun `child biome rules evaluate against the inherited union`() {
    registry.region("parent").biomes { allowTags("taiga") }
    registry
      .region("child")
      .biomes { blockNames("minecraft:old_growth_pine_taiga") }
      .parent("parent")

    val root = registry.buildTree("parent")
    val child = root.children.single { it.name == "child" }

    assertAll(
      { assertEquals(setOf("taiga"), child.biomes!!.allowedTags) },
      { assertEquals(setOf("minecraft:old_growth_pine_taiga"), child.biomes!!.blockedNames) },
      // allow-exclusive once an allow rule exists: an untagged biome fails even without blocks
      { assertFalse(child.biomes!!.evaluate("minecraft:plains", emptySet())) },
      // the child's block beats the inherited allow at the name tier
      { assertFalse(child.biomes!!.evaluate("minecraft:old_growth_pine_taiga", setOf("taiga"))) },
      // a taiga-tagged biome that is not blocked passes
      { assertTrue(child.biomes!!.evaluate("minecraft:pine_taiga", setOf("taiga"))) },
    )
  }

  @Test
  fun `child without its own biomes inherits the parent constraint at buildTree`() {
    registry.region("parent").biomes { allowTags("taiga") }
    registry.region("child").parent("parent")

    val root = registry.buildTree("parent")
    val child = root.children.single { it.name == "child" }

    assertAll(
      { assertNotNull(child.biomes) },
      { assertEquals(setOf("taiga"), child.biomes!!.allowedTags) },
    )
  }

  @Test
  fun `inherited parent rules never override explicit child rules`() {
    registry.region("parent").biomes { allowTags("taiga").blockNames("minecraft:plains") }
    registry.region("child").biomes { allowNames("minecraft:plains") }.parent("parent")

    val root = registry.buildTree("parent")
    val child = root.children.single { it.name == "child" }

    assertAll(
      { assertEquals(setOf("taiga"), child.biomes!!.allowedTags) },
      { assertEquals(setOf("minecraft:plains"), child.biomes!!.allowedNames) },
      { assertEquals(setOf("minecraft:plains"), child.biomes!!.blockedNames) },
      // the inherited block at the name tier still beats the child's own allow
      { assertFalse(child.biomes!!.evaluate("minecraft:plains", emptySet())) },
    )
  }

  @Test
  fun `archetype expands into region constraints at buildTree`() {
    registry.region("sea").archetype(Archetype.ocean())

    val region = registry.buildTree("sea")

    assertAll(
      { assertNotNull(region.climate?.continentalness) },
      // ocean pushes continentalness fully negative (below sea level)
      { assertTrue(region.climate!!.continentalness!!.max < 0) },
      // and reshapes the terrain via the continents density function
      { assertTrue(region.noise!!.densityFunctions.containsKey("continents")) },
    )
  }

  @Test
  fun `explicit region constraints win over the archetype`() {
    registry.region("shelf").archetype(Archetype.ocean()).climate { continentalness(1234, 5678) }

    val region = registry.buildTree("shelf")

    assertAll(
      { assertEquals(1234, region.climate!!.continentalness!!.min) },
      { assertEquals(5678, region.climate!!.continentalness!!.max) },
      // the archetype still fills the terrain lever the region left unset
      { assertTrue(region.noise!!.densityFunctions.containsKey("continents")) },
    )
  }

  @Test
  fun `loot constraints are propagated through buildTree`() {
    registry.region("loot_test_root").loot {
      allowNames("minecraft:diamond")
      blockTags("c:tools")
    }
    registry.setRoot("overworld", "loot_test_root")

    val root = registry.buildTree("loot_test_root")

    assertAll(
      { assertNotNull(root.loot) },
      { assertEquals(setOf("minecraft:diamond"), root.loot!!.allowedNames) },
      { assertEquals(setOf("c:tools"), root.loot!!.blockedTags) },
    )
  }

  @Test
  fun `mob constraints are propagated through buildTree`() {
    registry.region("mob_test_root").mobs {
      blockNames("minecraft:zombie")
      allowTags("c:passive")
    }

    val root = registry.buildTree("mob_test_root")

    assertAll(
      { assertNotNull(root.mobs) },
      { assertEquals(setOf("minecraft:zombie"), root.mobs!!.blockedNames) },
      { assertEquals(setOf("c:passive"), root.mobs!!.allowedTags) },
    )
  }

  @Test
  fun `forced structures survive buildTree on the declaring region only`() {
    registry.region("forced_root").structures { force("mymod:castle", budget = 40000) }
    registry.region("forced_child").apply {
      structuresBuilder
      parent("forced_root")
    }

    val root = registry.buildTree("forced_root")

    assertAll(
      { assertEquals(listOf(ForcedStructure("mymod:castle", 40000)), root.structures!!.forced) },
      {
        val child = root.children.single { it.name == "forced_child" }
        assertTrue(child.structures!!.forced.isEmpty())
      },
    )
  }

  @Test
  fun `parented hex ring shares the declared child identity and inherited constraints`() {
    registry.region("root").strategy(Strategy.hex("ring").tiling()).structures {
      blockNames("minecraft:stronghold")
    }
    registry.region("core").parent("root").radius(128).apply {
      noise {
        densityFunction("continents") { it.add(0.125) }
        blendWidth(12f)
      }
      structures { forceRadius("minecraft:village_plains", 32) }
    }
    registry.region("ring").parent("root").radius(80).apply {
      noise {
        densityFunction("continents") { it.add(0.5) }
        blendWidth(24f)
      }
      structures { forceRadius("minecraft:desert_pyramid", 32) }
    }
    val root = registry.buildTree("root")
    val declared = root.children.associateBy { it.name }
    val traverser = Traverser(1234, root)
    val coreStep = traverser.traverse(8, 8)
    assertTrue(coreStep.distance < 0f, "fixture needs an interior core hit")
    val core = coreStep.region
    assertSame(declared.getValue("core"), core)
    assertEquals("minecraft:village_plains", core.structures?.forced?.single()?.name)
    val gapStep = traverser.traverse(88, 8)
    assertTrue(gapStep.distance < 0f, "fixture needs an interior gap hit")
    val ring = gapStep.region
    val address = Address.serialize(gapStep.id)
    assertEquals("ring", ring.name)
    assertFalse(ring.hasChildren)
    val binding = CompiledNoiseRegistry.build(root)!!.bind("continents", "continents")!!
    assertEquals(12f, binding.get(core)?.blendWidth)
    assertEquals("minecraft:desert_pyramid", ring.structures?.forced?.single()?.name)
    val locator = Locator(1234, root)
    assertAll(
      { assertSame(declared.getValue("ring"), ring) },
      { assertEquals(24f, binding.get(ring)?.blendWidth) },
      { assertEquals(false, ring.structures?.selection?.evaluate("minecraft:stronghold", null)) },
      { assertSame(ring, locator.locate(address)?.region) },
      {
        val located = checkNotNull(locator.query(".ring", Address.deserialize(address)))
        assertSame(ring, located.region)
        assertEquals(address, located.chain.last().address)
        assertEquals(listOf("root", "ring"), located.chain.map { it.name })
      },
      { assertEquals(address, locator.query("#$address.ring")?.chain?.last()?.address) },
      { assertNull(locator.query(".core > .ring")) },
    )
  }

  @Test
  fun `parented surround and sea share declared child identity and inherited constraints`() {
    assertAll(
      { checkNamedSide(Strategy.surround("side")) },
      { checkNamedSide(Strategy.archipelago("side")) },
    )
  }

  private fun checkNamedSide(strategy: StrategySettings) {
    val registry = RegionRegistry()
    registry.region("root").strategy(strategy).structures { blockNames("minecraft:stronghold") }
    registry.region("core").parent("root").radius(128)
    registry.region("side").parent("root").radius(80).structures {
      forceRadius("minecraft:desert_pyramid", 32)
    }
    val root = registry.buildTree("root")
    val declared = root.children.single { it.name == "side" }
    val actual = root.strategy!!.targets.single { it.name == "side" }
    assertAll(
      { assertSame(declared, actual) },
      { assertEquals("minecraft:desert_pyramid", actual.structures?.forced?.single()?.name) },
      { assertEquals(false, actual.structures?.selection?.evaluate("minecraft:stronghold", null)) },
    )
  }

  @Test
  fun `floating hex ring retains its own rules and remains reachable`() {
    registry.region("root").strategy(Strategy.hex("ring").tiling()).structures {
      blockNames("minecraft:stronghold")
    }
    registry.region("core").parent("root").radius(128).noise {
      densityFunction("continents") { it.add(0.125) }
      blendWidth(12f)
    }
    registry
      .region("ring")
      .radius(80)
      .noise {
        densityFunction("continents") { it.add(0.5) }
        blendWidth(24f)
      }
      .structures {
        blockNames("minecraft:mansion")
        forceRadius("minecraft:desert_pyramid", 32)
      }
    val root = registry.buildTree("root")
    val target = root.strategy!!.targets.single { it.name == "ring" }
    val gap = Traverser(1234, root).traverse(88, 8)
    assertTrue(gap.distance < 0f, "fixture requires an interior gap hit")
    assertSame(target, gap.region)
    assertEquals("minecraft:desert_pyramid", target.structures?.forced?.single()?.name)
    assertEquals(false, target.structures?.selection?.evaluate("minecraft:mansion", null))
    assertEquals(true, target.structures?.selection?.evaluate("minecraft:stronghold", null))
    val binding = CompiledNoiseRegistry.build(root)!!.bind("continents", "continents")!!
    assertEquals(12f, binding.get(root.children.single { it.name == "core" })?.blendWidth)
    assertEquals(24f, binding.get(target)?.blendWidth)
  }

  @Test
  fun `visiting marker is cleared after a child build throws, so a later build is not permanently poisoned`() {
    val throwingStrategy =
      object : StrategySettings {
        override fun build(builder: RegionBuilder, children: Set<Region>): Strategy =
          throw IllegalStateException("boom")
      }
    registry.region("flaky").strategy(throwingStrategy)

    assertThrows(IllegalStateException::class.java) { registry.buildTree("flaky") }

    // Before the buildTree try/finally fix, the exception above left "flaky" stuck in the
    // registry's internal `visiting` set, so this second (now-valid) build would incorrectly be
    // treated as a self-cycle and silently return an empty region instead of throwing or building.
    registry.region("flaky").strategy(HexStrategy.builder())
    val region = registry.buildTree("flaky")

    assertTrue(region.strategy is HexStrategy)
  }

  @Test
  fun `origin anchor survives buildTree`() {
    registry.region("anchor").originAnchor().strategy(Strategy.voronoi())

    val region = registry.buildTree("anchor")

    assertTrue(region.originAnchor)
  }

  @Test
  fun `child region inherits narrative defaults but keeps its overrides`() {
    val worldDefaults =
      registry
        .region("parent")
        .climate {
          temperature(-600, -200)
          humidity(700, 900)
          precipitation("snow")
        }
        .height { range(48, 96) }
        .biomes { allowTags("taiga", "coniferous") }
        .structures {
          allowNames("minecraft:village")
          blockTags("ruins")
        }
        .strategy(Strategy.voronoi())

    val child =
      registry
        .region("child")
        .climate { temperature(100) }
        .biomes { blockNames("minecraft:old_growth_pine_taiga") }
        .inheritParent(worldDefaults)
        .build()

    assertAll(
      { assertEquals(100, child.climate!!.temperature!!.min) },
      { assertEquals(100, child.climate!!.temperature!!.max) },
      { assertEquals(700, child.climate!!.humidity!!.min) },
      { assertEquals(900, child.climate!!.humidity!!.max) },
      { assertEquals("snow", child.climate!!.precipitation) },
      { assertEquals(48, child.height!!.minY) },
      { assertEquals(96, child.height!!.maxY) },
      { assertEquals(setOf("taiga", "coniferous"), child.biomes!!.allowedTags) },
      { assertEquals(setOf("minecraft:old_growth_pine_taiga"), child.biomes!!.blockedNames) },
      { assertEquals(setOf("minecraft:village"), child.structures!!.selection!!.allowedNames) },
      { assertEquals(setOf("ruins"), child.structures!!.selection!!.blockedTags) },
      { assertTrue(child.strategy is VoronoiStrategy.Builder) },
      { assertNull(child.noise) },
      { assertNull(child.mobs) },
    )
  }
}
