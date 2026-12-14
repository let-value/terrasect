plugins {
  alias(libs.plugins.stonecutter)
  alias(libs.plugins.spotless)
  alias(libs.plugins.detekt)
}

stonecutter active "26.2.x"

MinecraftTestDsl(rootProject)

allprojects {
  repositories {
    mavenCentral()
    maven("https://maven.fabricmc.net/") {
      content { includeGroupAndSubgroups("net.fabricmc") }
    }
    exclusiveContent {
      forRepository { maven("https://api.modrinth.com/maven") { name = "Modrinth" } }
      filter { includeGroup("maven.modrinth") }
    }
    exclusiveContent {
      forRepository { maven("https://maven.sinytra.org") { name = "Sinytra" } }
      filter { includeGroupAndSubgroups("org.sinytra") }
    }
    exclusiveContent {
      forRepository {
        maven("https://thedarkcolour.github.io/KotlinForForge/") { name = "Kotlin for Forge" }
      }
      filter { includeGroup("thedarkcolour") }
    }
    exclusiveContent {
      forRepository { maven("https://jitpack.io") { name = "JitPack" } }
      filter { includeGroupAndSubgroups("com.github.komputing") }
    }
  }
}

val latestProject = "26.2.x"

stonecutter parameters
  {
    val loader = branch.id
    // e2e and e2e-compat build a Fabric client, so they also need the fabric.* property table.
    val propertyTags =
      if (loader == "e2e" || loader == "e2e-compat") arrayOf(loader, "fabric") else arrayOf(loader)
    properties { tags(current.project, *propertyTags) }
    constants {
      match(loader, "fabric", "neoforge")
      put("latest", current.project == latestProject)
    }
  }

spotless {
  java {
    target("common/src/**/*.java", "e2e/src/**/*.java")
    toggleOffOn()
    googleJavaFormat()
  }

  kotlin {
    target(
      "common/src/**/*.kt",
      "fabric/src/**/*.kt",
      "neoforge/src/**/*.kt",
      "e2e/src/**/*.kt",
      "e2e-compat/src/**/*.kt",
      "buildSrc/src/**/*.kt",
    )
    // gametest-client sources are latest-only, gated by whole-file `//? if latest {` Stonecutter
    // markers. ktfmt's googleStyle rewrites `//?` to `// ?`, which silently breaks the marker (the
    // block then never strips and fails to compile on older versions), so they can't be ktfmt'd.
    targetExclude("e2e/src/gametest-client/**")
    toggleOffOn()
    ktfmt().googleStyle()
  }

  kotlinGradle {
    target(
      "*.gradle.kts",
      "common/*.gradle.kts",
      "fabric/*.gradle.kts",
      "neoforge/*.gradle.kts",
      "e2e/*.gradle.kts",
      "e2e-compat/*.gradle.kts",
      "gradle/server-smoke.gradle.kts",
      "buildSrc/*.gradle.kts",
      "buildSrc/src/**/*.gradle.kts",
    )
    ktfmt().googleStyle()
  }

  format("misc") {
    target(".gitattributes", ".gitignore", "*.gradle")
    trimTrailingWhitespace()
    leadingTabsToSpaces()
    endWithNewline()
  }
}

detekt {
  toolVersion = libs.versions.detekt.get()
  buildUponDefaultConfig = true
  config.setFrom(files("config/detekt/detekt.yml"))
  baseline = file("config/detekt/baseline.xml")
  parallel = true
  // First-party Kotlin sources across the Stonecutter trees. The e2e/e2e-compat
  // entries must stay at the per-sourceset kotlin roots: detekt's
  // InvalidPackageDeclaration rule infers the source root from each input path.
  source.setFrom(
    "common/src/main/kotlin",
    "common/src/test/kotlin",
    "fabric/src/main/kotlin",
    "fabric/src/client/kotlin",
    "neoforge/src/main/kotlin",
    "buildSrc/src/main/kotlin",
    "e2e/src/gametest/kotlin",
    "e2e/src/gametest-client/kotlin",
    "e2e/src/gametest-server-old/kotlin",
    "e2e/src/server/kotlin",
    "e2e-compat/src/gametest/kotlin",
    "e2e-compat/src/gametestLatest/kotlin",
  )
}
