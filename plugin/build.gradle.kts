// For Paper and Spigot servers. One jar for every version from 1.18.2: it uses only their stable API.
plugins {
    java
}

group = "com.overlobby"
version = rootProject.property("mod.version") as String

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
    maven("https://maven.maxhenkel.de/repository/public")
}

java {
    toolchain { languageVersion = JavaLanguageVersion.of(17) }
}

base { archivesName = "overlobby-server" }

val bundled by configurations.creating

dependencies {
    compileOnly("io.papermc.paper:paper-api:1.18.2-R0.1-SNAPSHOT")
    // The server has it.
    compileOnly("io.netty:netty-transport:4.1.68.Final")
    compileOnly("de.maxhenkel.voicechat:voicechat-api:2.6.0")
    implementation(project(":shared"))
    bundled(project(":core")) { isTransitive = false }
    bundled(project(":shared")) { isTransitive = false }
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release = 17
}

tasks.withType<ProcessResources>().configureEach {
    val values = mapOf("version" to project.version)
    inputs.properties(values)
    filesMatching("plugin.yml") { expand(values) }
}

tasks.jar {
    dependsOn(bundled)
    from(bundled.elements.map { files -> files.map { zipTree(it) } }) { exclude("META-INF/**") }
    from(rootProject.file("LICENSE")) { rename { "LICENSE_overlobby" } }
    // Uses none of the server's own classes, so Paper has nothing to rename in it.
    manifest { attributes("paperweight-mappings-namespace" to "mojang") }
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

// A second plugin for smoke/run.py: puts the core without a network in. Never shipped.
val smoke by sourceSets.creating {
    java.srcDir(rootProject.file("mod/src/smoke/java"))
    java.include("**/FakeCore.java", "**/SmokePlugin.java")
    compileClasspath += sourceSets.main.get().output + sourceSets.main.get().compileClasspath
}
tasks.register<Jar>("smokeJars") {
    from(smoke.output)
    archiveClassifier = "smoke"
    destinationDirectory = layout.buildDirectory.dir("smoke")
}
