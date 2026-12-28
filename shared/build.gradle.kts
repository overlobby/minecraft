// What the mod and the plugin have in common, without Minecraft classes.
plugins {
    `java-library`
}

group = "com.overlobby"

repositories {
    mavenCentral()
    maven("https://maven.maxhenkel.de/repository/public")
}

java {
    toolchain { languageVersion = JavaLanguageVersion.of(17) }
}

dependencies {
    api(project(":core"))
    // Simple Voice Chat brings its own when it is there.
    compileOnly("de.maxhenkel.voicechat:voicechat-api:2.6.13")
    testImplementation("org.junit.jupiter:junit-jupiter:5.13.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.13.4")
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release = 17
}

tasks.test {
    useJUnitPlatform()
}
