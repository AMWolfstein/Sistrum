package com.amwolfstein.sistrum.parity.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class SecurityConfigParityTest {
    @Test
    fun manifest_disables_cleartext_and_declares_backup_rules() {
        val manifest =
            DocumentBuilderFactory
                .newInstance()
                .newDocumentBuilder()
                .parse(File("src/main/AndroidManifest.xml"))
        val application = manifest.getElementsByTagName("application").item(0) as org.w3c.dom.Element
        assertEquals("false", application.getAttribute("android:usesCleartextTraffic"))
        assertEquals("true", application.getAttribute("android:allowBackup"))
        assertEquals("@xml/data_extraction_rules", application.getAttribute("android:dataExtractionRules"))
        assertEquals("@xml/full_backup_content", application.getAttribute("android:fullBackupContent"))
    }

    @Test
    fun backup_rules_include_library_and_preferences_and_exclude_private_or_transient_files() {
        for (path in listOf("src/main/res/xml/data_extraction_rules.xml", "src/main/res/xml/full_backup_content.xml")) {
            val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(path))
            val elements =
                (0 until document.getElementsByTagName("*").length).map {
                    document.getElementsByTagName("*").item(it) as org.w3c.dom.Element
                }

            fun values(tag: String) =
                elements.filter { it.tagName == tag }.map {
                    it.getAttribute("domain") to it.getAttribute("path")
                }
            val includes = values("include").toSet()
            val excludes = values("exclude").toSet()
            assertTrue(path, ("file" to "amwolfstein.sistrum/") in includes)
            assertTrue(path, ("file" to "datastore/") in includes)
            assertTrue(path, ("sharedpref" to ".") in includes)
            assertTrue(path, ("file" to "logs/") in excludes)
            assertTrue(path, ("file" to "metadata-edits/") in excludes)
            assertTrue(path, ("file" to "plugins/") in excludes)
            assertTrue(path, ("file" to "amwolfstein.sistrum/artwork/") in excludes)
        }
    }

    @Test
    fun provision_script_installs_pinned_hash_verified_python_packages() {
        val script = File("../tools/provision.sh").readText()
        assertFalse(script.contains("--upgrade pip"))
        assertTrue(script.contains("--require-hashes"))
        assertTrue(script.contains("--only-binary=:all:"))
        assertTrue(script.contains("-r \"\${MOBILE}/tools/requirements-font.txt\""))
        val lock = File("../tools/requirements-font.txt").readText()
        assertTrue(lock.contains("fonttools==4.69.1"))
        assertTrue(lock.contains("brotli==1.2.1"))
        assertTrue(lock.contains("--hash=sha256:"))
    }

    @Test
    fun update_and_release_note_sources_use_https() {
        val update = File("src/main/kotlin/com/amwolfstein/sistrum/update/GitHubAppReleaseSource.kt").readText()
        assertFalse(update.contains("http://"))
        assertTrue(update.contains("https://raw.githubusercontent.com/AMWolfstein/Sistrum/"))
        val releaseNotes = File("src/main/kotlin/com/amwolfstein/sistrum/update/ReleaseNotesMarkdown.kt").readText()
        assertTrue(releaseNotes.contains("supportedSchemes() = listOf(\"https\")"))
        assertFalse(releaseNotes.contains("listOf(\"http\", \"https\")"))
    }
}
