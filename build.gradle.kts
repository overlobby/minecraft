// Each module builds itself; shared settings would only hide what a loader's plugin needs.

// What is only for tests must never be shipped: the file that lets the overlobby.test.* settings
// count, the core without a network and its remote control (mod/src/smoke), and the command-line
// program (core/src/cli). Looks into every jar of every module but those for tests, and fails the
// build if one is there.
val testOnly = listOf("overlobby-test.marker", "com/overlobby/smoke/", "com/overlobby/cli/")
subprojects {
    tasks.withType<Jar>().configureEach {
        if (name.startsWith("smoke") || name == "testSupportJar") return@configureEach
        val jar = archiveFile
        val forbidden = testOnly
        doLast {
            java.util.zip.ZipFile(jar.get().asFile).use { zip ->
                val found = zip.entries().asSequence().map { it.name }.firstOrNull { name -> forbidden.any(name::startsWith) }
                if (found != null) throw GradleException("${jar.get()} holds $found, which is only for tests")
            }
        }
    }
}
