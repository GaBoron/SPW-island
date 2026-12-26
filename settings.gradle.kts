import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Duration
import java.util.zip.ZipInputStream

pluginManagement {
    repositories {
        google { content { includeGroupByRegex("androidx\\..*") } }
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        gradlePluginPortal()
        mavenCentral()
        maven("https://jitpack.io") { content { includeGroup("com.github.Moriafly.spw-workshop-api") } }
    }
    resolutionStrategy {
        eachPlugin {
            if (requested.id.id == "com.xuncorp.spw.workshop") {
                useModule("com.github.Moriafly.spw-workshop-api:spw-workshop-gradle-plugin:${requested.version}")
            }
        }
    }
}
dependencyResolutionManagement {
    repositories {
        google { content { includeGroupByRegex("androidx\\..*") } }
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        maven("https://jitpack.io") { content { includeGroup("com.github.Moriafly.spw-workshop-api") } }
    }
}
rootProject.name = "dynamic-lyrics-island-for-spw"

fun resolveSpwHookHelper(): File {
    val version = providers.gradleProperty("spwHookHelperVersion").orNull?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?: error("Missing spwHookHelperVersion in gradle.properties")
    require(version.matches(Regex("^[0-9A-Za-z._-]+$"))) {
        "Invalid spwHookHelperVersion in gradle.properties: '$version'"
    }

    val isCi = System.getenv("CI")?.equals("true", ignoreCase = true) == true
    val disableLocalOverride = isCi ||
        providers.gradleProperty("release").orNull?.equals("true", ignoreCase = true) == true ||
        providers.gradleProperty("spwHookHelperDisableLocalOverride").orNull?.equals("true", ignoreCase = true) == true
    val localOverride = providers.gradleProperty("spwHookHelperLocalDir").orNull?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?: System.getenv("SPW_HOOK_HELPER_LOCAL_DIR")?.trim()?.takeIf { it.isNotEmpty() }

    if (localOverride != null) {
        if (!disableLocalOverride) {
            val dir = File(localOverride).let { if (it.isAbsolute) it else settingsDir.resolve(it) }.canonicalFile
            check(dir.resolve("settings.gradle.kts").isFile) {
                "Invalid spwHookHelperLocalDir: $dir (settings.gradle.kts not found)"
            }
            logger.lifecycle("Using local SPW Hook Helper override: {}", dir)
            return dir
        }
        logger.lifecycle("Ignoring spwHookHelperLocalDir in CI/release build; using SPW Hook Helper {}", version)
    }

    val cacheRoot = gradle.gradleUserHomeDir.resolve("caches/spw-hook-helper")
    val cachedDir = cacheRoot.resolve(version)
    val readyMarker = cachedDir.resolve(".spw-helper-ready")
    if (readyMarker.isFile && cachedDir.resolve("settings.gradle.kts").isFile) {
        return cachedDir
    }
    check(!gradle.startParameter.isOffline) {
        "SPW Hook Helper $version is not cached at $cachedDir and Gradle is running in offline mode."
    }

    cacheRoot.mkdirs()
    val url = "https://github.com/GaBoron/SPW-Hook-Helper/archive/refs/tags/v$version.zip"
    val zipFile = File.createTempFile("spw-hook-helper-$version-", ".zip", cacheRoot)
    val stagingDir = cacheRoot.resolve(".staging-$version-${ProcessHandle.current().pid()}-${System.nanoTime()}")
    try {
        logger.lifecycle("Downloading SPW Hook Helper v{} from {}", version, url)
        val client = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(Duration.ofSeconds(30))
            .build()
        val request = HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofMinutes(2))
            .header("User-Agent", "gradle-spw-hook-helper")
            .GET()
            .build()
        val response = client.send(request, HttpResponse.BodyHandlers.ofFile(zipFile.toPath()))
        check(response.statusCode() == 200) {
            "Failed to download SPW Hook Helper v$version from $url (HTTP ${response.statusCode()})"
        }

        stagingDir.mkdirs()
        val stagingRoot = stagingDir.toPath().normalize()
        ZipInputStream(zipFile.inputStream().buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val relativePath = entry.name.substringAfter('/', "")
                if (relativePath.isEmpty()) continue
                val target = stagingRoot.resolve(relativePath).normalize()
                check(target.startsWith(stagingRoot)) { "Unexpected zip entry: ${entry.name}" }
                if (entry.isDirectory) {
                    Files.createDirectories(target)
                } else {
                    Files.createDirectories(target.parent)
                    Files.copy(zip, target, StandardCopyOption.REPLACE_EXISTING)
                }
            }
        }
        check(stagingDir.resolve("settings.gradle.kts").isFile) {
            "Downloaded SPW Hook Helper v$version archive is missing settings.gradle.kts"
        }
        stagingDir.resolve(".spw-helper-ready").writeText("$url\n")

        if (!readyMarker.isFile) {
            if (cachedDir.exists()) cachedDir.deleteRecursively()
            try {
                Files.move(stagingDir.toPath(), cachedDir.toPath(), StandardCopyOption.ATOMIC_MOVE)
            } catch (_: Exception) {
                if (!readyMarker.isFile) {
                    Files.move(stagingDir.toPath(), cachedDir.toPath())
                }
            }
        }
    } finally {
        zipFile.delete()
        if (stagingDir.exists()) stagingDir.deleteRecursively()
    }
    check(readyMarker.isFile && cachedDir.resolve("settings.gradle.kts").isFile) {
        "SPW Hook Helper $version cache is incomplete at $cachedDir"
    }
    return cachedDir
}

includeBuild(resolveSpwHookHelper())
