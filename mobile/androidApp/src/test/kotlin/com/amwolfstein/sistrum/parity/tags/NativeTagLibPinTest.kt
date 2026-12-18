package com.amwolfstein.sistrum.parity.tags

import com.amwolfstein.sistrum.parity.support.TestReference
import com.amwolfstein.sistrum.parity.support.repoRoot
import com.amwolfstein.sistrum.parity.support.sha256
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.security.MessageDigest

/**
 * T004 dependency provenance. The Android build compiles the pinned TagLib
 * 2.3.2 release with the original C++ shim; the three upstream licence texts
 * are retained for the About screens and the T025 cleanup gate.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class, manifest = Config.NONE)
class NativeTagLibPinTest {
    @Test
    fun D_NTV_04_taglib_shim_is_the_pinned_original_plus_only_the_android_bridge() {
        val root = repoRoot()
        val fetch = File(root, "mobile/NativeTagLib/fetch.sh").readText()
        assertTrue("TagLib 2.3.2 is pinned", fetch.contains("VERSION=\"2.3.2\""))
        assertTrue(
            "the release URL is pinned",
            fetch.contains("https://taglib.org/releases/taglib-\${VERSION}.tar.gz"),
        )
        assertTrue(
            "the archive SHA-256 is verified",
            fetch.contains("3ca2d8afaa7f1cf7f6ed10e511ebc368bfacd6dcaa3dbfa690b89e502e8963dc"),
        )
        assertTrue(fetch.contains("sha256sum -c"))
        val cmake = File(root, "mobile/NativeTagLib/CMakeLists.txt").readText()
        assertTrue("static TagLib", cmake.contains("BUILD_SHARED_LIBS OFF"))
        assertTrue("C bindings", cmake.contains("BUILD_BINDINGS ON"))
        assertTrue("C++17", cmake.contains("cxx_std_17") || cmake.contains("CMAKE_CXX_STANDARD 17"))

        // The shim matches the pinned original byte for byte apart from the
        // approved symbol prefix rename; only the JNI bridge is new code and
        // it calls these three exported functions.
        for (relative in listOf(
            "Packages/NativeTagLib/Sources/NativeTagLib/Properties.cpp",
            "Packages/NativeTagLib/Sources/NativeTagLib/include/NativeTagLib.h",
        )) {
            val expected =
                TestReference
                    .text(relative)
                    .replace("airmedy_", "sistrum_")
                    .toByteArray(Charsets.UTF_8)
            assertEquals(
                "$relative was modified beyond the approved symbol rename",
                expected.toList(),
                File(root, "mobile/NativeTagLib/${relative.removePrefix("Packages/NativeTagLib/")}")
                    .readBytes()
                    .toList(),
            )
        }
        val shim = File(root, "mobile/NativeTagLib/Sources/NativeTagLib/Properties.cpp").readText()
        for (symbol in listOf("sistrum_bit_depth", "sistrum_codec", "sistrum_set_picture")) {
            assertTrue("$symbol missing from the shim", shim.contains(symbol))
        }
        val bridge = File(root, "mobile/androidApp/src/main/cpp/taglib_jni.cpp").readText()
        for (symbol in listOf("sistrum_bit_depth", "sistrum_codec", "taglib_complex_property_get")) {
            assertTrue("$symbol is not called through JNI", bridge.contains(symbol))
        }
        // The bit-depth and codec values for these formats are asserted field by
        // field in TagLibParityTest, which runs the same bridge.
    }

    @Test
    fun D_DEP_03_taglib_2_3_2_is_fetched_by_sha_and_built_with_the_cpp_shim() {
        val root = repoRoot()
        val readme = File(root, "mobile/NativeTagLib/README.md").readText()
        assertTrue(readme.contains("TagLib 2.3.2"))
        assertTrue(readme.contains("3ca2d8afaa7f1cf7f6ed10e511ebc368bfacd6dcaa3dbfa690b89e502e8963dc"))
        assertTrue(readme.contains("LGPL"))
        val cmake = File(root, "mobile/NativeTagLib/CMakeLists.txt").readText()
        assertTrue(cmake.contains("add_subdirectory"))
        assertTrue(cmake.contains("NativeTagLib"))
        assertTrue(cmake.contains("TAGLIB_STATIC"))
        for (name in listOf("COPYING.LGPL", "COPYING.MPL", "COPYING.UTFCPP")) {
            val retained = File(root, "mobile/NativeTagLib/$name")
            assertTrue("$name is retained", retained.isFile)
            assertEquals(
                "$name differs from the pinned original",
                TestReference.bytes("Packages/NativeTagLib/$name").toList(),
                retained.readBytes().toList(),
            )
        }
        // The bridge library is built by the same CMake project the gate runs.
        val cpp = File(root, "mobile/androidApp/src/main/cpp/CMakeLists.txt").readText()
        assertTrue(cpp.contains("NativeTagLib"))
        assertTrue(cpp.contains("sistrum_tags"))
    }

    @Test
    fun D_NTV_04_jni_bridge_checks_the_first_picture_before_copying_it() {
        val bridge = File(repoRoot(), "mobile/androidApp/src/main/cpp/taglib_jni.cpp").readText()
        assertTrue(
            "pictures are selected through the C++ variant API, not the copying C getter",
            bridge.contains("complexProperties(\"PICTURE\")"),
        )
        assertTrue(
            "the first picture is size-checked before the bridge copy",
            bridge.contains("image.size() <= kMaxArtworkBytes"),
        )
        assertTrue("JNI has a C++ exception boundary", bridge.contains("catch (const std::bad_alloc &)"))
        assertTrue("the JSON length is checked before narrowing to jsize", bridge.contains("numeric_limits<jsize>::max()"))
        assertTrue("JNI array writes are checked", bridge.contains("SetByteArrayRegion"))
        assertFalse("the bridge does not call the copying C picture getter", bridge.contains("taglib_complex_property_get("))
    }

    @Test
    fun D_DEP_03_cmake_only_builds_a_taglib_tree_tied_to_the_verified_archive() {
        val root = repoRoot()
        val cmake = File(root, "mobile/NativeTagLib/CMakeLists.txt").readText()
        assertFalse(
            "an existing CMakeLists.txt must not bypass verification",
            cmake.contains("if(NOT EXISTS \"${'$'}{TAGLIB_SOURCE}/CMakeLists.txt\")"),
        )
        assertTrue("the verified archive is checked on every configure", cmake.contains("COMMAND bash"))
        assertTrue(cmake.contains("fetch.sh"))
        assertTrue("the source path is build-owned", cmake.contains("CMAKE_CURRENT_BINARY_DIR}/taglib-src"))
        assertTrue("a caller's TAGLIB_SOURCE cache entry is overwritten", cmake.contains("CACHE INTERNAL"))
        assertFalse("a caller cannot keep a PATH override", cmake.contains("CACHE PATH \"Extracted TagLib source\""))
        val fetch = File(root, "mobile/NativeTagLib/fetch.sh").readText()
        assertTrue("the extracted tree carries an ownership marker", fetch.contains("OWNED=\".sistrum-taglib-build-owned\""))
        assertTrue("reuse is compared with a fresh extraction", fetch.contains("diff -r -q"))
        assertTrue("an external directory is refused", fetch.contains("refusing to delete a TagLib directory"))

        // These checks need the cached verified archive and host cmake; otherwise they are an
        // explicit skip instead of a network download inside a unit test.
        val archive = File(root, "mobile/build/taglib-cache/taglib-2.3.2.tar.gz")
        val archiveSha = "3ca2d8afaa7f1cf7f6ed10e511ebc368bfacd6dcaa3dbfa690b89e502e8963dc"
        assumeTrue(
            "cached verified TagLib archive is missing (run mobile/NativeTagLib/fetch.sh once)",
            archive.isFile && sha256(archive.readBytes()) == archiveSha,
        )
        assumeTrue("cmake is required for the TagLib configure check", commandAvailable("cmake"))
        assumeTrue("bash is required for the TagLib fetch check", commandAvailable("bash"))
        val temporary = File(System.getProperty("java.io.tmpdir"), "sistrum-taglib-pin-${System.nanoTime()}")
        try {
            // A modified tree is re-extracted from the verified archive.
            val owned = File(temporary, "owned")
            assertEquals("seed extraction failed", 0, runFetch(root, owned).first)
            val modified = File(owned, "CMakeLists.txt").readText() + "# modified after extraction\n"
            File(owned, "CMakeLists.txt").writeText(modified)
            val rerun = runFetch(root, owned)
            assertEquals("re-extraction failed: ${rerun.second}", 0, rerun.first)
            assertFalse(
                "a modified tree cannot be built",
                File(owned, "CMakeLists.txt").readText().contains("modified after extraction"),
            )

            // Nothing stored beside the tree can vouch for it: edits, extra files
            // and forged records from the earlier manifest scheme are all discarded.
            val pristine = File(owned, "CMakeLists.txt").readText()
            File(owned, "CMakeLists.txt").writeText(modified)
            File(owned, ".sistrum-taglib-manifest.sha256").writeText("forged\n")
            File(owned, "injected.cmake").writeText("# not in the archive\n")
            assertEquals(0, runFetch(root, owned).first)
            assertEquals(pristine, File(owned, "CMakeLists.txt").readText())
            assertFalse(File(owned, "injected.cmake").exists())
            assertFalse(File(owned, ".sistrum-taglib-manifest.sha256").exists())

            // An identical tree is kept, so incremental builds stay incremental.
            val probe = File(owned, "CMakeLists.txt")
            assertTrue(probe.setLastModified(1_000_000_000_000L))
            assertEquals(0, runFetch(root, owned).first)
            assertEquals(1_000_000_000_000L, probe.lastModified())

            // A directory this script did not create is never deleted.
            val external = File(temporary, "external")
            external.mkdirs()
            val sentinel = File(external, "CMakeLists.txt")
            sentinel.writeText("# external checkout\n")
            val refused = runFetch(root, external)
            assertFalse("fetch.sh must refuse an external directory", refused.first == 0)
            assertEquals("# external checkout\n", sentinel.readText())
            assertFalse(File(external, ".sistrum-taglib-build-owned").exists())

            // A CMake TAGLIB_SOURCE override still builds in a build-owned path.
            val externalForConfigure = File(temporary, "external-configure").apply { mkdirs() }
            File(externalForConfigure, "sentinel.txt").writeText("do not touch\n")
            val build = File(temporary, "build")
            val configure =
                ProcessBuilder(
                    "cmake",
                    "-S",
                    File(root, "mobile/androidApp/src/main/cpp").path,
                    "-B",
                    build.path,
                    "-DTAGLIB_SOURCE=${externalForConfigure.path}",
                ).redirectErrorStream(true).start()
            val output = configure.inputStream.readBytes().toString(Charsets.UTF_8)
            assertEquals("cmake configure failed: $output", 0, configure.waitFor())
            assertEquals("do not touch\n", File(externalForConfigure, "sentinel.txt").readText())
            assertTrue("the build-owned source exists", File(build, "native-taglib/taglib-src/CMakeLists.txt").isFile)
        } finally {
            temporary.deleteRecursively()
        }
    }

    private fun commandAvailable(command: String): Boolean =
        runCatching {
            val process = ProcessBuilder(command, "--version").redirectErrorStream(true).start()
            process.inputStream.readBytes()
            process.waitFor() == 0
        }.getOrDefault(false)

    private fun runFetch(
        root: File,
        destination: File,
    ): Pair<Int, String> {
        val process =
            ProcessBuilder(
                "bash",
                File(root, "mobile/NativeTagLib/fetch.sh").path,
                destination.path,
            ).redirectErrorStream(true).start()
        val output = process.inputStream.readBytes().toString(Charsets.UTF_8)
        return process.waitFor() to output
    }
}
