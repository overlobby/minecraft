plugins {
    `java-library`
}

group = "com.overlobby"

repositories {
    mavenCentral()
}

java {
    toolchain { languageVersion = JavaLanguageVersion.of(17) }
}

// Only with the file in here on the class path do the overlobby.test.* settings count. Other modules'
// tests get it with project(path = ":core", configuration = "testSupport").
val testSupport: SourceSet = sourceSets.create("testSupport")
val testSupportJar = tasks.register<Jar>("testSupportJar") {
    from(testSupport.output)
    archiveClassifier = "test-support"
}
configurations.consumable("testSupport")
artifacts.add("testSupport", testSupportJar)

// OverlobbyCli: shares a local port without the game, for end-to-end tests. Never in the jar.
val cli: SourceSet = sourceSets.create("cli") {
    compileClasspath += sourceSets.main.get().output
    runtimeClasspath += sourceSets.main.get().output + testSupport.output
}

dependencies {
    testRuntimeOnly(testSupport.output)
    testImplementation("org.junit.jupiter:junit-jupiter:5.13.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.13.4")
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release = 17
    options.compilerArgs.addAll(listOf("-Xlint:all,-serial,-try", "-Werror"))
}

// The same tests on the Java of newer games: ./gradlew :core:test -PtestJava=21
val testJava = providers.gradleProperty("testJava").map(String::toInt).orElse(17)

tasks.test {
    useJUnitPlatform()
    javaLauncher = javaToolchains.launcherFor { languageVersion = testJava.map(JavaLanguageVersion::of) }
    maxParallelForks = 2
    maxHeapSize = "768m"
    // MemoryTest runs it as a program of its own.
    inputs.files(cli.runtimeClasspath)
    systemProperty("cliClasspath", cli.runtimeClasspath.asPath)
    inputs.files(tasks.jar)
    systemProperty("shippedJar", tasks.jar.get().archiveFile.get().asFile.path)
    testLogging {
        events("failed", "skipped")
        showStandardStreams = true
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

tasks.jar {
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

// ./gradlew :core:cli --args="25565 --folder /tmp/x"
tasks.register<JavaExec>("cli") {
    group = "application"
    description = "Shares a local TCP port through the core, for tests without the game."
    classpath = cli.runtimeClasspath
    mainClass = "com.overlobby.cli.OverlobbyCli"
    standardInput = System.`in`
    systemProperties(System.getProperties().mapKeys { it.key.toString() }.filterKeys { it.startsWith("overlobby.test.") })
}
