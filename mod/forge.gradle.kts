import net.neoforged.moddevgradle.legacyforge.tasks.RemapJar

// Forge for Minecraft before 1.20.2. Its jar is renamed to Forge's names when it is built.
plugins {
    id("net.neoforged.moddev.legacyforge")
}

apply(from = rootProject.file("mod/common.gradle.kts"))

legacyForge {
    version = property("forge") as String
}

dependencies {
    annotationProcessor("org.spongepowered:mixin:0.8.5:processor")
}

mixin {
    add(sourceSets.main.get(), "overlobby.refmap.json")
}

listOf("main", "smoke").forEach { set ->
    sourceSets[set].java.exclude("**/NeoForge*.java", "**/Fabric*.java")
    sourceSets[set].resources.exclude("fabric.mod.json", "META-INF/neoforge.mods.toml")
}

tasks.jar {
    archiveClassifier = "forge"
    manifest { attributes("MixinConfigs" to "overlobby.mixins.json") }
}
val smokeJar = tasks.named<Jar>("smokeJar")
smokeJar { destinationDirectory = layout.buildDirectory.dir("devlibs") }
tasks.register<RemapJar>("smokeJars") {
    input = smokeJar.flatMap { it.archiveFile }
    obfuscation.configureNamedToSrgOperation(remapOperation)
    libraries.from(sourceSets["smoke"].compileClasspath)
    archiveClassifier = "smoke-forge"
    destinationDirectory = layout.buildDirectory.dir("smoke")
}
