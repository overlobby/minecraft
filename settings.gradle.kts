pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
        maven("https://maven.fabricmc.net/")
        maven("https://maven.neoforged.net/releases/")
        maven("https://maven.kikugie.dev/releases")
    }
}

plugins {
    // Downloads the JDKs that are not installed.
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
    // One source for many Minecraft versions: comments such as "//? if >=26.4" in mod/src.
    id("dev.kikugie.stonecutter") version "0.10.1"
}

rootProject.name = "overlobby-minecraft"

include("core")
include("shared")
include("mod")
include("plugin")

stonecutter {
    create("mod") {
        versions("26.4", "26.3", "26.2", "26.1.2")
        // Minecraft before 26.1 has unreadable names and needs another build.
        listOf("1.21.11", "1.21.1", "1.20.1", "1.19.2", "1.18.2").forEach { version(it).buildscript = "remap.gradle.kts" }
        listOf("1.20.1", "1.19.2", "1.18.2").forEach { version("$it-forge", it).buildscript = "forge.gradle.kts" }
        vcsVersion = "26.4"
    }
}
