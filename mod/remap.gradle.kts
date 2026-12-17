import net.fabricmc.loom.task.RemapJarTask

// Minecraft before 26.1. The jar for Fabric is renamed to Fabric's names; NeoForge runs the readable
// ones, so the jar before that step is the one for NeoForge (1.20.5 and newer).
plugins {
    id("net.fabricmc.fabric-loom-remap")
}

apply(from = rootProject.file("mod/common.gradle.kts"))

repositories {
    maven("https://maven.neoforged.net/releases/")
}

val neoforge = findProperty("neoforge.loader") as String?

dependencies {
    minecraft("com.mojang:minecraft:${property("minecraft")}")
    mappings(loom.officialMojangMappings())
    modImplementation("net.fabricmc:fabric-loader:${property("fabric.loader")}")
    if (neoforge != null) {
        compileOnly("net.neoforged.fancymodloader:loader:$neoforge") { isTransitive = false }
    }
}

listOf("main", "smoke").forEach {
    sourceSets[it].java.exclude("**/Forge*.java")
    if (neoforge == null) sourceSets[it].java.exclude("**/NeoForge*.java")
}

// Each loader gets a jar that only it accepts. "jar" and "smokeJar" hold everything, with readable names.
val devlibs = layout.buildDirectory.dir("devlibs")
tasks.named<Jar>("smokeJar") { destinationDirectory = devlibs }

fun part(name: String, all: String, vararg without: String) = tasks.register<Jar>(name) {
    from(tasks.named<Jar>(all).map { zipTree(it.archiveFile) }) {
        exclude(*without)
        exclude("META-INF/MANIFEST.MF")
    }
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

val notFabric = arrayOf("META-INF/neoforge.mods.toml", "**/NeoForge*.class")
val fabricPart = part("fabricPart", "jar", *notFabric)
fabricPart { archiveClassifier = "fabric-readable"; destinationDirectory = devlibs }
tasks.named<RemapJarTask>("remapJar") {
    inputFile = fabricPart.flatMap { it.archiveFile }
    archiveClassifier = "fabric"
}
val smokeFabricPart = part("smokeFabricPart", "smokeJar", *notFabric)
smokeFabricPart { archiveClassifier = "smoke-fabric-readable"; destinationDirectory = devlibs }
val smokeJars = mutableListOf<TaskProvider<*>>(tasks.register<RemapJarTask>("smokeFabricJar") {
    inputFile = smokeFabricPart.flatMap { it.archiveFile }
    archiveClassifier = "smoke-fabric"
    destinationDirectory = layout.buildDirectory.dir("smoke")
})

if (neoforge != null) {
    val notNeoForge = arrayOf("fabric.mod.json", "**/Fabric*.class")
    val neoforgeJar = part("neoforgeJar", "jar", *notNeoForge)
    neoforgeJar { archiveClassifier = "neoforge" }
    tasks.named("assemble") { dependsOn(neoforgeJar) }
    val smokeNeoForgeJar = part("smokeNeoForgeJar", "smokeJar", *notNeoForge)
    smokeNeoForgeJar { archiveClassifier = "smoke-neoforge"; destinationDirectory = layout.buildDirectory.dir("smoke") }
    smokeJars += smokeNeoForgeJar
}
tasks.register("smokeJars") { dependsOn(smokeJars) }
