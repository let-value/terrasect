import groovy.json.JsonSlurper
import java.io.File
import java.io.IOException
import java.util.jar.Manifest
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

abstract class VerifyNeoForgeNightConfig : DefaultTask() {
  @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val artifact: RegularFileProperty

  @TaskAction fun verify() = verifyNeoForgeNightConfig(artifact.get().asFile)
}

internal fun verifyNeoForgeNightConfig(artifact: File) {
  val metadataPath = "META-INF/jarjar/metadata.json"
  val classPath = Regex("^(?:META-INF/versions/[0-9]+/)?com/electronwill/nightconfig/.*\\.class$")
  fun reject(path: String): Nothing =
    throw GradleException(
      "NeoForge artifact $artifact contains Night Config at $path; NeoForge supplies Night Config, so remove it from the production jar and JarJar metadata."
    )

  ZipFile(artifact).use { jar ->
    val entries = jar.entries().asSequence().toList()
    entries.firstOrNull { classPath.matches(it.name) }?.let { reject(it.name) }
    val nestedPaths =
      entries
        .filter {
          !it.isDirectory &&
            it.name.startsWith("META-INF/jarjar/") &&
            it.name.endsWith(".jar", true)
        }
        .mapTo(linkedSetOf()) { it.name }
    jar.getEntry(metadataPath)?.let { metadata ->
      try {
        val root =
          jar.getInputStream(metadata).reader(Charsets.UTF_8).use { JsonSlurper().parse(it) }
        val jars = (root as? Map<*, *>)?.get("jars") as? List<*> ?: error("expected a jars array")
        jars.forEach { item ->
          val record = item as? Map<*, *> ?: error("expected a jar object")
          val identifier =
            record["identifier"] as? Map<*, *> ?: error("expected an identifier object")
          val group = identifier["group"] as? String ?: error("expected an identifier group")
          val name = identifier["artifact"] as? String ?: error("expected an identifier artifact")
          val path =
            (record["path"] as? String)?.takeIf { it.isNotBlank() } ?: error("expected a jar path")
          if (group == "com.electronwill.night-config" && name in setOf("core", "toml")) {
            reject("$metadataPath ($group:$name, $path)")
          }
          nestedPaths.add(path)
        }
      } catch (e: GradleException) {
        throw e
      } catch (e: Exception) {
        throw GradleException(
          "Cannot verify NeoForge artifact $artifact: malformed $metadataPath: ${e.message}",
          e,
        )
      }
    }
    fun verifyModule(manifest: Manifest, path: String) {
      val module = manifest.mainAttributes.getValue("Automatic-Module-Name")
      if (
        module in setOf("com.electronwill.nightconfig.core", "com.electronwill.nightconfig.toml")
      ) {
        reject("$path (automatic module $module)")
      }
    }

    jar.getEntry("META-INF/MANIFEST.MF")?.let { entry ->
      jar.getInputStream(entry).use { verifyModule(Manifest(it), entry.name) }
    }
    for (path in nestedPaths) {
      val nested = jar.getEntry(path)
      if (nested == null || nested.isDirectory) {
        throw GradleException(
          "Cannot verify NeoForge artifact $artifact: missing JarJar artifact $path"
        )
      }
      try {
        ZipInputStream(jar.getInputStream(nested)).use { zip ->
          var hasEntry = false
          while (true) {
            val entry = zip.nextEntry ?: break
            hasEntry = true
            val location = "$path!/${entry.name}"
            if (classPath.matches(entry.name)) reject(location)
            if (entry.name.equals("META-INF/MANIFEST.MF", ignoreCase = true)) {
              verifyModule(Manifest(zip), location)
            }
          }
          if (!hasEntry) {
            throw GradleException(
              "Cannot verify NeoForge artifact $artifact: empty or invalid JarJar artifact $path"
            )
          }
        }
      } catch (e: IOException) {
        throw GradleException(
          "Cannot verify NeoForge artifact $artifact: invalid JarJar artifact $path",
          e,
        )
      }
    }
  }
}
