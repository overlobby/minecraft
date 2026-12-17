plugins {
    id("dev.kikugie.stonecutter")
    id("net.fabricmc.fabric-loom") version "1.20.2" apply false
    id("net.fabricmc.fabric-loom-remap") version "1.20.2" apply false
    id("net.neoforged.moddev.legacyforge") version "2.0.150" apply false
}

stonecutter active "26.4"

stonecutter parameters {
    constants["forge"] = node.metadata.project.endsWith("-forge")
}
