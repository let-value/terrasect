import java.io.ByteArrayOutputStream
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.gradle.api.GradleException
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class VerifyNeoForgeNightConfigTest {
  @TempDir lateinit var directory: Path

  private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
    val bytes = ByteArrayOutputStream()
    ZipOutputStream(bytes).use { zip ->
      entries.forEach { (name, content) ->
        zip.putNextEntry(ZipEntry(name))
        zip.write(content)
        zip.closeEntry()
      }
    }
    return bytes.toByteArray()
  }

  private fun verify(vararg entries: Pair<String, ByteArray>) {
    val file = directory.resolve("production.jar").toFile()
    file.writeBytes(zip(*entries))
    verifyNeoForgeNightConfig(file)
  }

  private fun entry(name: String, content: String = "") = name to content.toByteArray()

  @Test
  fun `accepts valid artifact and unrelated embedded jar`() {
    verify(
      entry("terrasect/Mod.class"),
      "META-INF/jarjar/renamed.jar" to zip(entry("other/Library.class")),
      entry(
        "META-INF/jarjar/metadata.json",
        """{"jars":[{"identifier":{"group":"other","artifact":"lib"},"path":"META-INF/jarjar/renamed.jar"}]}""",
      ),
    )
  }

  @Test
  fun `rejects root classes including versioned classes`() {
    for (path in
      listOf(
        "com/electronwill/nightconfig/core/Config.class",
        "META-INF/versions/21/com/electronwill/nightconfig/toml/TomlParser.class",
      )) {
      val error = assertThrows(GradleException::class.java) { verify(entry(path)) }
      assertTrue(error.message!!.contains(path))
    }
  }

  @Test
  fun `rejects classes inside renamed nested jar`() {
    val path = "META-INF/jarjar/renamed.jar"
    val error =
      assertThrows(GradleException::class.java) {
        verify(path to zip(entry("com/electronwill/nightconfig/toml/TomlParser.class")))
      }
    assertTrue(
      error.message!!.contains("$path!/com/electronwill/nightconfig/toml/TomlParser.class")
    )
  }

  @Test
  fun `follows metadata paths outside the standard jarjar directory`() {
    val path = "different/location/library.bin"
    val metadata =
      entry(
        "META-INF/jarjar/metadata.json",
        """{"jars":[{"identifier":{"group":"other","artifact":"lib"},"path":"$path"}]}""",
      )
    verify(metadata, path to zip(entry("other/Library.class")))
    val error =
      assertThrows(GradleException::class.java) {
        verify(metadata, path to zip(entry("com/electronwill/nightconfig/toml/TomlParser.class")))
      }
    assertTrue(
      error.message!!.contains("$path!/com/electronwill/nightconfig/toml/TomlParser.class")
    )
    assertTrue(
      assertThrows(GradleException::class.java) {
          verify(metadata)
        }
        .message!!
        .contains("missing JarJar artifact $path")
    )
  }

  @Test
  fun `rejects duplicate automatic module even when no Night Config class path is present`() {
    val path = "META-INF/jarjar/renamed.jar"
    val manifest =
      entry(
        "META-INF/MANIFEST.MF",
        "Manifest-Version: 1.0\nAutomatic-Module-Name: com.electronwill.nightconfig.toml\n\n",
      )
    val error =
      assertThrows(GradleException::class.java) {
        verify(path to zip(manifest, entry("other/Library.class")))
      }
    assertTrue(error.message!!.contains("automatic module com.electronwill.nightconfig.toml"))
    val rootError = assertThrows(GradleException::class.java) { verify(manifest) }
    assertTrue(rootError.message!!.contains("META-INF/MANIFEST.MF"))
  }

  @Test
  fun `rejects unreadable or empty nested artifact`() {
    val path = "META-INF/jarjar/broken.jar"
    for (bytes in listOf("not a jar".toByteArray(), zip())) {
      val error = assertThrows(GradleException::class.java) { verify(path to bytes) }
      assertTrue(error.message!!.contains(path))
    }
  }

  @Test
  fun `rejects stale metadata for core and toml`() {
    for (name in listOf("core", "toml")) {
      val error =
        assertThrows(GradleException::class.java) {
          verify(
            entry(
              "META-INF/jarjar/metadata.json",
              """{"jars":[{"identifier":{"group":"com.electronwill.night-config","artifact":"$name"},"path":"missing.jar"}]}""",
            )
          )
        }
      assertTrue(error.message!!.contains("com.electronwill.night-config:$name"))
      assertTrue(error.message!!.contains("missing.jar"))
    }
  }

  @Test
  fun `rejects malformed metadata`() {
    for (metadata in
      listOf(
        "{",
        "{}",
        """{"jars":[{"identifier":{"group":"com.electronwill.night-config"}}]}""",
      )) {
      val error =
        assertThrows(GradleException::class.java) {
          verify(entry("META-INF/jarjar/metadata.json", metadata))
        }
      assertTrue(error.message!!.contains("malformed META-INF/jarjar/metadata.json"))
    }
  }
}
