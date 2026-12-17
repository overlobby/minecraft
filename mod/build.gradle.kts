// Minecraft 26.1 and newer has readable names, so one jar is for Fabric and NeoForge.
plugins {
    id("net.fabricmc.fabric-loom")
}

apply(from = rootProject.file("mod/common.gradle.kts"))

repositories {
    maven("https://maven.neoforged.net/releases/")
}

dependencies {
    minecraft("com.mojang:minecraft:${property("minecraft")}")
    implementation("net.fabricmc:fabric-loader:${property("fabric.loader")}")
    compileOnly("net.neoforged.fancymodloader:loader:${property("neoforge.loader")}") { isTransitive = false }
}

tasks.register("smokeJars") { dependsOn("smokeJar") }

listOf("main", "smoke").forEach { sourceSets[it].java.exclude("**/Forge*.java") }
