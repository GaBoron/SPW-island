// Build layout adapted from Moriafly/spw-workshop-api. See licenses/SPW-Workshop-Example-LICENSE.txt.
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.gradle.internal.os.OperatingSystem
import com.xuncorp.spw.workshop.gradle.PluginPermission

plugins {
    kotlin("jvm") version "2.4.20"
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.20"
    id("com.xuncorp.spw.workshop") version "0.1.0-dev23"
    `java-library`
}
group = "io.github.gaboron"
java { toolchain { languageVersion.set(JavaLanguageVersion.of(25)) } }
kotlin { compilerOptions {
    jvmTarget.set(JvmTarget.JVM_25)
    freeCompilerArgs.add("-jvm-default=no-compatibility")
} }
val workshop = "com.github.Moriafly.spw-workshop-api:spw-workshop-api:0.1.0-dev23"
val projectUrl = providers.gradleProperty("projectUrl")
val currentOs = OperatingSystem.current()
val metadataSources = configurations.create("metadataSources") { isTransitive = false }
val skikoNative = configurations.create("skikoNative") { isTransitive = false }
val skikoVersion = "0.150.1"
dependencies {
    compileOnly(kotlin("stdlib"))
    compileOnly(workshop) { isTransitive = false }
    compileOnly("org.pf4j:pf4j:3.12.0")
    compileOnly("net.java.dev.jna:jna:5.17.0")
    compileOnly("net.java.dev.jna:jna-platform:5.17.0")
    implementation("net.jthink:jaudiotagger:3.0.1")
    implementation("com.google.code.gson:gson:2.11.0")
    // HostPlayerObservation runs with SPW's own Compose UI runtime.
    compileOnly("org.jetbrains.compose.ui:ui-desktop:1.12.1")
    compileOnly("org.jetbrains.compose.runtime:runtime-desktop:1.12.1")
    implementation("org.jetbrains.skiko:skiko-awt:$skikoVersion")
    skikoNative("org.jetbrains.skiko:skiko-awt-runtime-windows-x64:$skikoVersion")
    metadataSources("net.jthink:jaudiotagger:3.0.1:sources")
}
configurations.named("runtimeClasspath") {
    // SPW owns JNA, Kotlin stdlib and kotlinx-coroutines; do not leave duplicate JARs in lib/.
    exclude(group = "net.java.dev.jna")
    exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib")
    exclude(group = "org.jetbrains.kotlinx")
}
tasks.processResources {
    doFirst {
        check(currentOs.isWindows) { "Build the plugin on Windows with the native toolchains installed" }
    }
    from("native/shared-fonts/MiSansVF.ttf") { into("fonts") }
    dependsOn("buildWindowsTray", "buildWindowsGlass", "buildWindowsEngine")
    from(layout.buildDirectory.file("native/spw-island-tray.exe")) { into("native") }
    from(layout.buildDirectory.file("native/spw-island-glass.dll")) { into("native") }
    from(layout.buildDirectory.file("native/spw-island-engine.dll")) { into("native") }
    from({ zipTree(skikoNative.singleFile) }) {
        into("native/skiko")
        include("skiko-windows-x64.dll", "icudtl.dat")
    }
    inputs.property("projectUrl", projectUrl)
    filesMatching("project.properties") {
        expand("projectUrl" to projectUrl.get())
    }
}
spmod {
    PluginClass = "io.github.gaboron.spwisland.host.IslandPlugin"
    PluginId = "io.github.gaboron.spwisland"
    PluginName = "灵动词岛 for SPW"
    PluginVersion = project.version.toString()
    PluginProvider = "GaBoron"
    PluginDescription = "SPW 灵动词岛插件：逐字歌词、桌面悬浮与播放控制"
    PluginHasConfig = true
    PluginOpenSourceUrl = projectUrl.get()
    PluginPermissions = listOf(PluginPermission.LIBRARY_READ, PluginPermission.KEY_BINDINGS, PluginPermission.CLASS_TRANSFORM)
}
tasks.register<Zip>("sourceArchive") {
    archiveFileName.set("spw-island-${project.version}-source.zip")
    destinationDirectory.set(layout.buildDirectory.dir("distributions"))
    from("src") { into("src"); exclude("test/**") }
    from("native") {
        into("native")
        exclude("**/bin/**", "**/obj/**")
    }
    from("test") { into("test") }
    from("gradle") { into("gradle") }
    from("tools/build-native.ps1") { into("tools") }
    from("licenses") { into("licenses") }
    from("docs") { into("docs") }
    from("build.gradle.kts", "settings.gradle.kts", "gradle.properties", "gradlew.bat",
        "README.md", "LICENSE", "THIRD_PARTY_NOTICES.md", ".gitignore")
}

val jdkHome = javaToolchains.launcherFor(java.toolchain).map { it.metadata.installationPath }
for (component in listOf("glass", "engine", "tray")) {
    tasks.register<Exec>("buildWindows" + component.replaceFirstChar { it.uppercase() }) {
        val extension = if (component == "tray") "exe" else "dll"
        val output = layout.buildDirectory.file("native/spw-island-$component.$extension")
        inputs.files(fileTree("native/$component") { include("*.cpp", "*.h") })
        inputs.file("tools/build-native.ps1")
        outputs.file(output)
        onlyIf { currentOs.isWindows }
        executable = "powershell.exe"
        args("-NoProfile", "-File", file("tools/build-native.ps1").absolutePath,
            "-Component", component, "-Output", output.get().asFile.absolutePath)
        if (component == "engine") {
            inputs.files(jdkHome.map { it.file("include/jni.h") }, jdkHome.map { it.file("include/win32/jni_md.h") })
            args("-JavaHome", jdkHome.get().asFile.absolutePath)
        }
    }
}

tasks.named<Zip>("plugin") {
    val libraryNames by lazy {
        val artifacts = configurations.runtimeClasspath.get().resolvedConfiguration.resolvedArtifacts
        val duplicates = artifacts.groupBy { it.file.name }.filterValues { it.size > 1 }.keys
        artifacts.associate { artifact ->
            artifact.file.canonicalPath to if (artifact.file.name in duplicates) {
                "${artifact.moduleVersion.id.group}-${artifact.file.name}"
            } else artifact.file.name
        }
    }
    dependsOn(tasks.jar, "sourceArchive")
    archiveFileName.set("spw-island-${project.version}.spmod")
    eachFile {
        if (path.startsWith("lib/")) {
            name = libraryNames[file.canonicalPath] ?: name
        }
    }
    into("licenses") { from("licenses") }
    into("source") { from(tasks.named("sourceArchive")); from(metadataSources) }
    from("LICENSE", "THIRD_PARTY_NOTICES.md", "README.md")
}

// Keep regression checks independent of a host process and a test framework.
kotlin.sourceSets.named("test") { kotlin.setSrcDirs(listOf("test")) }
dependencies { testImplementation(kotlin("stdlib")) }
configurations.testCompileOnly { extendsFrom(configurations.compileOnly.get()) }
val regressionTest = tasks.register<JavaExec>("regressionTest") {
    group = "verification"
    description = "Run deterministic regression checks without SPW or network access"
    dependsOn(tasks.testClasses)
    classpath = sourceSets["test"].runtimeClasspath + sourceSets["main"].compileClasspath
    mainClass.set("io.github.gaboron.spwisland.RegressionChecks")
    systemProperty("skiko.library.path", layout.buildDirectory.dir("resources/main/native/skiko").get().asFile)
}
tasks.test {
    dependsOn(regressionTest)
    // Assertions execute above; there are no JUnit tests to discover.
    enabled = false
}

tasks.register<JavaExec>("glassBenchmark") {
    group = "verification"
    description = "Measure offline Direct3D glass frames and optionally write or compare reference PNGs"
    dependsOn(tasks.testClasses)
    classpath = sourceSets["test"].runtimeClasspath + sourceSets["main"].compileClasspath
    mainClass.set("io.github.gaboron.spwisland.ui.gpu.GlassBenchmark")
    systemProperty("skiko.library.path", layout.buildDirectory.dir("resources/main/native/skiko").get().asFile)
}

val hookVersion = providers.gradleProperty("spwHookHelperVersion").orNull?.trim()
    ?.takeIf { it.isNotEmpty() }
    ?: error("Missing spwHookHelperVersion in gradle.properties")
val embeddedHooks = configurations.create("embeddedHooks") {
    isCanBeConsumed = false
    isTransitive = false
}
dependencies.add(embeddedHooks.name, "io.github.gaboron:spw-hook-helper:$hookVersion")
configurations.compileOnly { extendsFrom(embeddedHooks) }
configurations.testImplementation { extendsFrom(embeddedHooks) }

val verifyEmbeddedHooks = tasks.register("verifyEmbeddedHooks") {
    val expected = "spw-hook-helper-$hookVersion.jar"
    val jars = embeddedHooks.elements
    inputs.files(jars)
    doLast {
        val jar = jars.get().single().asFile
        check(jar.name == expected) {
            "SPW Hook Helper version mismatch: expected $expected from gradle.properties, got ${jar.name} ($jar)"
        }
    }
}
tasks.named("compileKotlin") { dependsOn(verifyEmbeddedHooks) }

tasks.named<Zip>("plugin") {
    into("classes") {
        from(embeddedHooks.elements.map { files ->
            val jar = files.single().asFile
            check(jar.name == "spw-hook-helper-$hookVersion.jar") { "Unexpected SPW Hook Helper: $jar" }
            zipTree(jar)
        })
        include("io/github/gaboron/spwhooks/**", "META-INF/spw-hook-helper.kotlin_module")
    }
}
