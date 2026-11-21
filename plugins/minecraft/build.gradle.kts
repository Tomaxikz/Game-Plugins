plugins {
    base
    alias(libs.plugins.shadow) apply false
}

fun readVersion(): String {
    System.getenv("BRIDGE_VERSION")?.takeIf { it.isNotBlank() }?.let { return it.trim() }
    var dir: File? = rootDir
    while (dir != null) {
        val f = File(dir, "VERSION")
        if (f.isFile) return f.readText().trim()
        dir = dir.parentFile
    }
    return "0.0.0-dev"
}

allprojects {
    group = "dev.playermanager.bridge"
    version = readVersion()
}

// Conventions shared by every Java module (core, bukkit, proxies, mod-loader common code).
// Mod-loader modules that need a newer Java release override `options.release` themselves.
subprojects {
    plugins.withType<JavaPlugin> {
        extensions.configure<JavaPluginExtension> {
            toolchain.languageVersion.set(JavaLanguageVersion.of(17))
        }
        tasks.withType<JavaCompile>().configureEach {
            options.encoding = "UTF-8"
            options.release.set(8)
            options.compilerArgs.addAll(listOf("-Xlint:-options"))
        }
        tasks.withType<Test>().configureEach {
            useJUnitPlatform()
            testLogging { events("passed", "skipped", "failed"); showStandardStreams = false }
        }
    }
}

// The server and game APIs we compile and test against (spigot-api 1.13.2, velocity-api, bungeecord-api, and for the
// mod loaders Minecraft's own libraries) pull in library versions with published vulnerabilities. None of them is
// bundled into a release jar and the bridge uses none of them directly, but they sit on the build and test
// classpaths, so they are pinned to fixed releases here (same major line, so the APIs we compile against stay put).
// On a server the game's own copies are used, not these.
val patchedLibraries = mapOf(
    "com.google.code.gson:gson" to "2.15.0",       // GHSA-4jrv-ppp4-jm57 (fixed 2.8.9)
    "com.google.guava:guava" to "33.8.0-jre",      // GHSA-xxph-c9ww-hj94 (fixed 33.7.2) and older advisories
    "org.yaml:snakeyaml" to "2.7",                 // GHSA-mjmj-j48q-9wg2 (fixed 2.0) and the 1.x DoS advisories
    "junit:junit" to "4.13.2",                     // GHSA-269g-pwp5-87pp (fixed 4.13.1)
    "at.yawk.lz4:lz4-java" to "1.14.1",            // GHSA-343h-94h5-c4wr and four more (fixed 1.11.4)
    "org.codehaus.plexus:plexus-utils" to "3.6.1", // GHSA-6fmv-xxpf-w3cw (fixed 3.6.1)
)
/** Whole library families whose modules must share one version: requested major line -> fixed release. */
val patchedFamilies = listOf(
    Triple("io.netty", "4.2.", "4.2.21.Final"),               // GHSA-558v-64gr-wgg4, GHSA-mj4r-2hfc-f8p6, GHSA-8c42-7qj2-3j46, ...
    Triple("org.apache.logging.log4j", "2.", "2.26.1"),       // GHSA-qv9r-c865-cp47 (fixed 2.26.1)
    Triple("org.jline", "3.", "3.30.15"),                     // GHSA-5q95-hrpc-m3w3 (fixed 3.30.15)
)
val pluginModules = setOf("core", "bukkit", "proxy", "velocity", "bungeecord", "universal")
/** In mod-loader modules only these: the loaders' own configurations (Minecraft jars, mappings) are not touched. */
val standardClasspaths = setOf("compileClasspath", "runtimeClasspath", "testCompileClasspath", "testRuntimeClasspath")
subprojects {
    val pluginModule = name in pluginModules
    // NeoForge pins every Minecraft library to the game's exact version with strict constraints
    // (net.neoforged:minecraft-dependencies), which cannot and should not be overridden.
    if (path.startsWith(":neoforge")) return@subprojects
    configurations.configureEach {
        if (!pluginModule && name !in standardClasspaths) return@configureEach
        // commons-lang 2.x has no fixed release (GHSA-j288-q9x7-2f5v). Only spigot-api 1.13.2 brings it; compiling needs
        // none of it, but the Bukkit API calls its Validate at runtime, so it stays only where the Bukkit tests run.
        // Excluded on resolved classpaths only: an exclude on a declaring configuration is inherited by every classpath built from it.
        if (pluginModule && isCanBeResolved && !(project.name == "bukkit" && name == "testRuntimeClasspath")) {
            exclude(group = "commons-lang", module = "commons-lang")
        }
        resolutionStrategy.eachDependency {
            val v = requested.version ?: return@eachDependency
            patchedLibraries["${requested.group}:${requested.name}"]?.let { useVersion(it); because("known vulnerabilities in $v") }
            for ((group, line, fixed) in patchedFamilies) {
                if (requested.group == group && v.startsWith(line)) { useVersion(fixed); because("known vulnerabilities in $v") }
            }
        }
    }
}

// `./gradlew buildAll` builds every release jar into build/release/ (named per releases.md section 3).
// Worker B: when you add fabric/neoforge/forge modules, add `dependsOn(":fabric:build")` etc. below (or guard with findProject).
tasks.register("buildAll") {
    group = "build"
    description = "Builds every release jar into build/release/ (universal now; mod loaders when added)."
    dependsOn(":universal:build")
    // Loader projects may be parents (e.g. :fabric) of per-version projects (:fabric:v26); build them all.
    listOf("fabric", "neoforge", "forge").forEach { n ->
        findProject(":$n")?.let { p -> p.allprojects.forEach { sub -> dependsOn(sub.tasks.matching { it.name == "build" }) } }
    }
}
