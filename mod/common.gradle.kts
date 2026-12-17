// What every Minecraft version's build has in common. The build scripts next to this one only choose
// the loader's plugin.
val mc = project.name.substringBefore('-')
// Asked here: inside a task, hasProperty would ask the task.
val forge = project.hasProperty("forge")
val javaVersion = (findProperty("java") as String).toInt()

group = "com.overlobby"
version = rootProject.property("mod.version") as String

extensions.configure<JavaPluginExtension> {
    toolchain { languageVersion = JavaLanguageVersion.of(javaVersion) }
}

extensions.configure<BasePluginExtension> {
    archivesName = "overlobby-" + findProperty("jar")
}

val bundled by configurations.creating

dependencies {
    "implementation"(project(":shared"))
    bundled(project(":core")) { isTransitive = false }
    bundled(project(":shared")) { isTransitive = false }
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release = javaVersion
}

tasks.withType<ProcessResources>().configureEach {
    val values = mapOf(
        "version" to project.version,
        "java" to javaVersion,
        // Only Forge needs one, and the others complain about a missing one.
        "refmap" to if (forge) "\"refmap\": \"overlobby.refmap.json\",\n  " else "",
        "pack" to (findProperty("pack") ?: ""),
        "fabric_range" to findProperty("range.fabric"),
        "forge_range" to findProperty("range.forge"),
    )
    inputs.properties(values)
    filesMatching(listOf("fabric.mod.json", "overlobby.mixins.json", "META-INF/*.toml", "com/overlobby/mod/version.txt")) { expand(values) }
    // Forge wants to see one; the others make their own.
    if (forge) filesMatching("pack.mcmeta") { expand(values) } else exclude("pack.mcmeta", "META-INF/mods.toml")
}

tasks.named<Jar>("jar") {
    dependsOn(bundled)
    from(bundled.elements.map { files -> files.map { zipTree(it) } }) { exclude("META-INF/**") }
    from(rootProject.file("LICENSE")) { rename { "LICENSE_overlobby" } }
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

// Tests in the real game: smoke/run.py. Never part of the mod.
val sourceSets = extensions.getByType<SourceSetContainer>()
val main = sourceSets["main"]
val smoke by sourceSets.creating {
    compileClasspath += main.output + main.compileClasspath
}
tasks.register<Jar>("smokeJar") {
    from(smoke.output)
    archiveClassifier = "smoke"
    destinationDirectory = layout.buildDirectory.dir("smoke")
}
