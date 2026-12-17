package com.amwolfstein.sistrum.parity.harness

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * T001 reference harness checks. The method names carry the parity row IDs so
 * the M001 gate can bind each row to a test that really ran.
 *
 * Everything is read from the pinned baseline with `git show`, so the checks
 * keep working after the desktop sources are removed in T025.
 */
class ReferenceHarnessTest {
    private val root: File = repoRoot()
    private val baseline = "e03ae81"

    @Test
    fun D_NTV_15_dependencyDownloadsArePinnedAndVerified() {
        val build = text("mobile/tools/parity/build.sh")
        val provision = text("mobile/tools/provision.sh")
        assertTrue(build.contains("set -euo pipefail"))
        assertTrue(build.contains("sha256sum -c"))
        assertTrue(build.contains("BASE=\"$baseline\""))
        assertTrue(build.contains("git -C \"\${ROOT}\" archive \"\${BASE}\""))

        val dependencies = listOf(
            Dependency("scripts/build-ffmpeg-darwin.sh", "FFMPEG"),
            Dependency("scripts/build-aubio-darwin.sh", "AUBIO"),
            Dependency("scripts/build-fftw3-darwin.sh", "FFTW"),
            Dependency("scripts/fetch-taglib.sh", "TAGLIB", bare = true),
        )
        for (dependency in dependencies) {
            val original = gitText("show", "$baseline:${dependency.script}")
            val version = match(original, dependency.versionPattern())
            val sha256 = match(original, dependency.shaPattern())
            assertTrue("${dependency.script} version $version is not pinned", build.contains("\"$version\""))
            assertTrue("${dependency.script} SHA-256 is not pinned", build.contains(sha256))
            if (dependency.bare) {
                assertTrue(
                    "${dependency.script} URL is not pinned",
                    build.contains("https://taglib.org/releases/taglib-\${TAGLIB_VERSION}.tar.gz"),
                )
            } else {
                val url = match(original, dependency.urlPattern())
                assertTrue("${dependency.script} URL is not pinned", build.contains(url))
            }
        }

        // Lua and the Android FFmpeg build are provisioned through the original scripts.
        val lua = gitText("show", "$baseline:scripts/fetch-lua.sh")
        val luaVersion = match(lua, Regex("""(?m)^VERSION="([^"]+)""""))
        val luaSha = match(lua, Regex("""(?m)^SHA256="([0-9a-f]{64})""""))
        assertTrue(provision.contains("scripts/fetch-lua.sh"))
        assertTrue(lua.contains("VERSION=\"$luaVersion\""))
        assertTrue(lua.contains(luaSha))
        assertTrue(lua.contains("shasum -a 256 -c -"))

        val androidFfmpeg = gitText("show", "$baseline:scripts/build-ffmpeg-android.sh")
        val androidSha = match(androidFfmpeg, Regex("""(?m)^FFMPEG_SHA256="([0-9a-f]{64})""""))
        assertTrue(provision.contains("scripts/build-ffmpeg-android.sh arm64-v8a"))
        assertTrue(androidFfmpeg.contains("--check"))
        assertTrue(androidSha.isNotEmpty())
    }

    @Test
    fun D_TST_09_libraryFixturesMatchThePinnedBaseline() {
        val inventory = Json.parseToJsonElement(text("workflow/tasks/M001/checks.json"))
            .jsonObject.getValue("fixtures").jsonArray.map { it.toString().trim('"').substringAfterLast('/') }
        val directory = File(root, "SistrumTests/LibraryFixtures.bundle")
        val actual = directory.listFiles().orEmpty().filter { it.isFile }.map { it.name }.toSet()
        assertEquals("fixture inventory differs from checks.json", inventory.toSet(), actual)
        for (name in inventory) {
            val baselinePath = "AirmedyTests/LibraryFixtures.bundle/$name"
            val currentPath = "SistrumTests/LibraryFixtures.bundle/$name"
            assertEquals("$name differs from $baseline", gitBytes("show", "$baseline:$baselinePath").toList(),
                File(root, currentPath).readBytes().toList())
        }
    }

    @Test
    fun D_TST_09_vectorsNameExistingOriginalTests() {
        val areas = setOf("queue", "lexorank", "m3u8", "mood", "palette", "lyrics", "timeline")
        val directory = File(root, "mobile/androidApp/src/test/resources/parity/vectors")
        val files = directory.listFiles().orEmpty().filter { it.extension == "json" }.map { it.nameWithoutExtension }.toSet()
        assertEquals("vector areas differ from the gate list", areas, files)
        for (area in areas) {
            val vectors = Json.parseToJsonElement(File(directory, "$area.json").readText()).jsonObject
            assertTrue("$area vectors are empty", vectors.isNotEmpty())
            for (key in vectors.keys) {
                val separator = key.indexOf('#')
                val testFile = if (separator < 0) key else key.substring(0, separator)
                val source = gitText("show", "$baseline:AirmedyTests/$testFile.swift")
                assertTrue("$area names an empty $testFile.swift", source.isNotBlank())
                if (separator >= 0) {
                    val method = key.substring(separator + 1)
                    assertTrue(
                        "$area names a missing method $testFile#$method",
                        Regex("""\bfunc\s+${Regex.escape(method)}\b""").containsMatchIn(source),
                    )
                }
            }
        }
    }

    @Test
    fun D_TST_09_goldenOutputsCoverEveryFixtureAndSignal() {
        val parity = File(root, "mobile/androidApp/src/test/resources/parity")
        val fixtures = Json.parseToJsonElement(text("workflow/tasks/M001/checks.json"))
            .jsonObject.getValue("fixtures").jsonArray
            .map { it.toString().trim('"').substringAfterLast('/') }
            .filter { it != "README.md" }
        assertEquals(15, fixtures.size)
        for (name in fixtures) {
            for (kind in listOf("tags", "analysis")) {
                val output = File(parity, "$kind/$name.json")
                assertTrue("missing golden $kind output for $name", output.isFile)
                Json.parseToJsonElement(output.readText())
            }
        }
        val dff = Json.parseToJsonElement(File(parity, "analysis/sample.dff.json").readText()).jsonObject
        assertEquals("the original flags must fail on sample.dff", "\"FFA_ERR_OPEN\"", dff.getValue("error").toString())
        assertEquals("-1", dff.getValue("code").toString())
        for (name in fixtures.filter { it != "sample.dff" }) {
            val analysis = Json.parseToJsonElement(File(parity, "analysis/$name.json").readText()).jsonObject
            assertTrue("$name has no analyzer result", analysis.containsKey("loudness_lufs"))
        }
        val signals = Regex("""(?m)^\s{4}'([a-z0-9]+)':""")
            .findAll(text("workflow/tasks/M001/tools/signals.py"))
            .map { it.groupValues[1] }
            .toSet()
        assertEquals(9, signals.size)
        for (name in signals) {
            val output = File(parity, "analysis/signal-$name.json")
            assertTrue("missing golden analysis for signal $name", output.isFile)
            Json.parseToJsonElement(output.readText())
        }
        assertFalse("golden manifest is empty", File(root, "mobile/parity/golden.sha256").readText().isBlank())
    }

    @Test
    fun D_TST_10_taglibFixturesKeepProvenanceAndLicenses() {
        val readme = text("SistrumTests/LibraryFixtures.bundle/README.md")
        assertTrue(readme.contains("TagLib 2.3.2"))
        assertTrue(readme.contains("https://github.com/taglib/taglib/tree/v2.3.2/tests/data"))
        for (name in listOf(
            "mac-399-tagged.ape", "click.wv", "empty10ms.dsf", "empty10ms.dff",
            "test.ogg", "correctness_gain_silent_output.opus",
        )) {
            assertTrue("README does not record $name", readme.contains(name))
        }
        for (name in listOf("sample.ape", "sample.wv", "sample.dsf", "sample.dff", "sample.ogg", "sample.opus")) {
            val fixture = File(root, "SistrumTests/LibraryFixtures.bundle/$name")
            assertTrue("$name is missing", fixture.isFile && fixture.length() > 0)
        }
        val attribution = gitBytes("show", "$baseline:Packages/NativeTagLib/AUTHORS")
        assertTrue("TagLib AUTHORS is missing from $baseline", attribution.isNotEmpty())
        val retainedDirectory = File(root, "mobile/NativeTagLib")
        for (name in listOf("COPYING.LGPL", "COPYING.MPL", "COPYING.UTFCPP")) {
            val path = "Packages/NativeTagLib/$name"
            val original = gitBytes("show", "$baseline:$path")
            assertTrue("$name attribution is missing from $baseline", original.isNotEmpty())
            if (retainedDirectory.isDirectory) {
                val retained = File(retainedDirectory, name)
                assertTrue("$name retained Android copy is missing", retained.isFile)
                assertEquals("$name retained Android copy differs from $baseline", original.toList(),
                    retained.readBytes().toList())
            }
        }
    }

    private data class Dependency(
        val script: String,
        val prefix: String,
        val bare: Boolean = false,
    ) {
        fun versionPattern() = if (bare) Regex("""(?m)^VERSION="([^"]+)"""") else Regex("""(?m)^${prefix}_VERSION="([^"]+)"""")
        fun shaPattern() = if (bare) Regex("""(?m)^SHA256="([0-9a-f]{64})"""") else Regex("""(?m)^${prefix}_SHA256="([0-9a-f]{64})"""")
        fun urlPattern() = if (bare) Regex("""(?m)^${prefix}_URL="([^"]+)"""") else Regex("""(?m)^${prefix}_URL="([^"]+)"""")
    }

    private fun match(text: String, pattern: Regex): String =
        pattern.find(text)?.groupValues?.get(1) ?: error("pattern not found: ${pattern.pattern}")

    private fun text(path: String): String = File(root, path).readText()

    private fun gitText(vararg arguments: String): String = gitBytes(*arguments).toString(Charsets.UTF_8)

    private fun gitBytes(vararg arguments: String): ByteArray {
        val process = ProcessBuilder(listOf("git", "-C", root.path) + arguments)
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.readBytes()
        check(process.waitFor() == 0) { "git ${arguments.joinToString(" ")} failed: ${output.toString(Charsets.UTF_8)}" }
        return output
    }

    private fun repoRoot(): File {
        var directory: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (directory != null) {
            if (File(directory, ".git").exists()) return directory
            directory = directory.parentFile
        }
        error("cannot find the repository root from ${System.getProperty("user.dir")}")
    }
}
