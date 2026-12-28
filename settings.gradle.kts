import java.io.File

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
        exclusiveContent {
            forRepository {
                ivy("https://github.com/GaBoron/SPW-Hook-Helper/releases/download") {
                    patternLayout { artifact("v[revision]/[artifact]-[revision].[ext]") }
                    metadataSources { artifact() }
                }
            }
            filter { includeModule("io.github.gaboron", "spw-hook-helper") }
        }
        google { content { includeGroupByRegex("androidx\\..*") } }
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        maven("https://jitpack.io") { content { includeGroup("com.github.Moriafly.spw-workshop-api") } }
    }
}
rootProject.name = "dynamic-lyrics-island-for-spw"

fun resolveSpwHookHelperLocal(): File? {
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

    return null
}

resolveSpwHookHelperLocal()?.let { includeBuild(it) }
