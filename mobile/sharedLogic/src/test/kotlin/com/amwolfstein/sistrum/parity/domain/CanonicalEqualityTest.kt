package com.amwolfstein.sistrum.parity.domain

import com.amwolfstein.sistrum.domain.LibraryPolicy
import com.amwolfstein.sistrum.domain.LibrarySettings
import com.amwolfstein.sistrum.domain.canonicalEquals
import com.amwolfstein.sistrum.domain.canonicalKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Swift String/Set equality is canonical; every user-text policy comparison uses this helper. */
class CanonicalEqualityTest {
    @Test
    fun `canonical equality treats precomposed and decomposed text as equal`() {
        assertTrue(canonicalEquals("\u00E9", "e\u0301"))
        assertTrue(canonicalEquals("Bj\u00F6rk", "Bjo\u0308rk"))
        assertFalse(canonicalEquals("\u00E9", "e"))
        assertEquals(canonicalKey("\u00E9"), canonicalKey("e\u0301"))
    }

    @Test
    fun `library path containment uses canonical equality and prefix`() {
        assertTrue(LibraryPolicy.contains("/Music/\u00E9", "/Music/e\u0301/song.flac"))
        assertTrue(LibraryPolicy.contains("/Music/e\u0301", "/Music/\u00E9/song.flac"))
        assertTrue(LibraryPolicy.contains("/Music/\u00E9", "/Music/\u00E9"))
        assertFalse(LibraryPolicy.contains("/Music/\u00E9", "/Music/other/song.flac"))
    }

    @Test
    fun `configured delimiter spelling is preserved after canonical validation`() {
        val settings = LibrarySettings(artists = listOf("\u00E9"))
        settings.validate()
        assertEquals("\u00E9", settings.artists.single())
    }
}
