package com.amwolfstein.sistrum.parity.artwork

import com.amwolfstein.sistrum.artwork.ArtworkPalette
import com.amwolfstein.sistrum.artwork.PlaylistCover
import com.amwolfstein.sistrum.domain.ThemeColors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Port of `AirmedyTests/ArtworkPaletteTests.swift` (desktop palette_test.go vectors). */
class PaletteParityTest {
    private typealias RGB = ArtworkPalette.RGB

    @Test
    fun D_ART_07_kmeans_uses_three_clusters_ten_iterations_and_deterministic_seeds() {
        val pixels = List(90) { RGB(254, 254, 254) } + List(10) { RGB(190, 35, 55) }
        val centers = ArtworkPalette.kMeans(pixels, requested = 3, iterations = 10)
        assertEquals(3, centers.size)
        assertEquals(centers, ArtworkPalette.kMeans(pixels, requested = 3, iterations = 10))
        val vibrant = centers[ArtworkPalette.mostVibrant(centers, listOf(90, 10, 0))]
        assertTrue(vibrant.r >= 150, "$vibrant")
        assertTrue(vibrant.g <= 100, "$vibrant")
        assertTrue(vibrant.b <= 100, "$vibrant")

        val varied = List(300) { index -> RGB(index % 256, (index * 7) % 256, (index * 13) % 256) }
        val first = ArtworkPalette.kMeans(varied, requested = 3, iterations = 10)
        assertEquals(first, ArtworkPalette.kMeans(varied, requested = 3, iterations = 10))
        assertEquals(3, first.size)

        // k never exceeds the number of distinct input pixels.
        assertEquals(1, ArtworkPalette.kMeans(listOf(RGB(1, 2, 3)), requested = 3, iterations = 10).size)
        assertEquals(emptyList(), ArtworkPalette.kMeans(emptyList(), requested = 3, iterations = 10))

        // This vector separates one pass from the converged result: one pass
        // lands on a different set of centers.
        val iterationVector =
            listOf(
                RGB(110, 105, 252),
                RGB(180, 210, 244),
                RGB(83, 1, 160),
                RGB(131, 25, 229),
                RGB(236, 164, 31),
            )
        val onePass = ArtworkPalette.kMeans(iterationVector, requested = 3, iterations = 1)
        val tenPasses = ArtworkPalette.kMeans(iterationVector, requested = 3, iterations = 10)
        assertEquals(
            listOf(RGB(140, 113, 241), RGB(236, 164, 31), RGB(83, 1, 160)),
            onePass,
        )
        assertEquals(
            listOf(RGB(145, 157, 248), RGB(236, 164, 31), RGB(107, 13, 194)),
            tenPasses,
        )
        assertNotEquals(onePass, tenPasses)
    }

    @Test
    fun D_ART_07_extract_uses_the_ten_iteration_production_caller() {
        // These centers change between nine and ten iterations, so this goes
        // through ArtworkPalette.extract (not kMeans directly) and fails if the
        // production caller at ArtworkPalette.kt:26 stops using ten iterations.
        val vector =
            listOf(
                RGB(184, 85, 92),
                RGB(147, 147, 108),
                RGB(133, 85, 232),
                RGB(57, 69, 175),
                RGB(67, 117, 96),
                RGB(119, 114, 105),
                RGB(182, 26, 42),
                RGB(92, 146, 92),
                RGB(175, 149, 231),
                RGB(131, 4, 245),
                RGB(134, 44, 155),
                RGB(60, 240, 228),
                RGB(248, 120, 39),
                RGB(117, 133, 229),
                RGB(100, 176, 91),
                RGB(205, 82, 74),
                RGB(165, 101, 8),
                RGB(53, 33, 27),
                RGB(237, 78, 197),
                RGB(188, 175, 145),
                RGB(222, 6, 13),
                RGB(132, 99, 163),
                RGB(127, 107, 167),
                RGB(28, 93, 35),
                RGB(136, 137, 148),
                RGB(116, 104, 47),
                RGB(212, 77, 42),
                RGB(128, 239, 173),
                RGB(220, 90, 190),
                RGB(159, 188, 101),
            )
        assertEquals(
            ThemeColors(
                vibrant = "#A14829",
                muted = "#77A780",
                dominant = "#A14829",
                backdrop = "#8E6C7B",
            ),
            ArtworkPalette.extract(vector, vector),
        )
    }

    @Test
    fun D_ART_08_vibrant_is_saturation_weighted_and_dominant_is_the_largest_cluster() {
        val centers = listOf(RGB(164, 198, 233), RGB(56, 94, 112), RGB(183, 94, 96))
        assertEquals(0, ArtworkPalette.mostVibrant(centers, counts = listOf(3993, 90, 13)))
        assertEquals(0, ArtworkPalette.largest(listOf(3993, 90, 13)))
        assertEquals(0, ArtworkPalette.largest(listOf(10, 10, 10)))

        // A micro accent under 0.4% is ignored even when it is the most colorful.
        val tinyAccent = listOf(RGB(0, 0, 0), RGB(255, 0, 0), RGB(0, 0, 0))
        assertEquals(0, ArtworkPalette.mostVibrant(tinyAccent, counts = listOf(100_000, 100, 100)))

        // Below 2% colorfulness is damped by sqrt(ratio / 0.02).
        val mutedBlue = ArtworkPalette.vibrance(RGB(56, 94, 112))
        val vividRed = ArtworkPalette.vibrance(RGB(255, 0, 0))
        assertEquals(true, vividRed > mutedBlue)
        assertEquals(0.0, ArtworkPalette.vibrance(RGB(0, 0, 0)), 1e-12)
        assertEquals(0.0, ArtworkPalette.vibrance(RGB(255, 255, 255)), 1e-12)
    }

    @Test
    fun D_ART_09_muted_prefers_a_remaining_cluster_or_falls_back_to_the_backdrop() {
        val centers = listOf(RGB(8, 9, 68), RGB(253, 253, 163), RGB(161, 115, 135))
        val backdrop = RGB(32, 34, 76)
        assertEquals(
            backdrop,
            ArtworkPalette.muted(centers, counts = listOf(3690, 381, 25), vibrant = 1, dominant = 0, backdrop = backdrop),
        )
        assertEquals(
            centers[1],
            ArtworkPalette.muted(centers, counts = listOf(2043, 1473, 580), vibrant = 2, dominant = 0, backdrop = backdrop),
        )
        // Exactly 2% qualifies: count * 50 == total.
        val exact =
            ArtworkPalette.muted(
                centers,
                counts = listOf(49, 2, 49),
                vibrant = 0,
                dominant = 2,
                backdrop = backdrop,
            )
        assertEquals(centers[1], exact)
        // Under 2% falls back.
        val under =
            ArtworkPalette.muted(
                centers,
                counts = listOf(50, 1, 49),
                vibrant = 0,
                dominant = 2,
                backdrop = backdrop,
            )
        assertEquals(backdrop, under)
    }

    @Test
    fun D_ART_10_average_hex_and_hex_parsing_match_the_desktop_contract() {
        assertEquals(RGB(30, 50, 70), ArtworkPalette.average(listOf(RGB(20, 40, 60), RGB(40, 60, 80))))
        assertEquals(RGB(0, 0, 0), ArtworkPalette.average(emptyList()))
        assertEquals("#FF0000", ArtworkPalette.hex(RGB(255, 0, 0)))
        assertEquals("#0000FF", ArtworkPalette.hex(RGB(0, 0, 255)))
        assertEquals("#800000", ArtworkPalette.hex(RGB(128, 0, 0)))
        assertEquals("#E11D48", ArtworkPalette.hex(RGB(225, 29, 72)))

        assertEquals(RGB(255, 0, 0), ArtworkPalette.parseHex("#FF0000"))
        assertEquals(RGB(255, 0, 0), ArtworkPalette.parseHex("#ff0000"))
        assertEquals(RGB(234, 88, 12), ArtworkPalette.parseHex(" #ea580c "))
        assertEquals(RGB(234, 88, 12), ArtworkPalette.parseHex("\u00A0#ea580c\u00A0"))
        for (invalid in listOf("#F00", "#12345678", "red", "#GG0000", "#１２３４５６", "")) {
            assertNull(ArtworkPalette.parseHex(invalid), invalid)
        }
    }

    @Test
    fun D_ART_11_default_palette_is_the_desktop_fallback() {
        assertEquals(
            ThemeColors(vibrant = "#E11D48", muted = "#6B7280", dominant = "#1F2937", backdrop = "#1F2937"),
            ArtworkPalette.fallback,
        )
        assertEquals(ArtworkPalette.fallback, ArtworkPalette.extract(emptyList(), emptyList()))
        assertEquals("#E11D48", ArtworkPalette.extract(emptyList(), emptyList()).vibrant)

        // Non-empty pixels with no backdrop sample still use the integer mean of an empty list.
        val colors = ArtworkPalette.extract(listOf(RGB(200, 20, 30)), emptyList())
        assertEquals("#C8141E", colors.vibrant)
        assertEquals("#000000", colors.backdrop)
    }

    @Test
    fun D_TST_20_palette_vectors_are_reproduced_exactly() {
        val centers = listOf(RGB(164, 198, 233), RGB(56, 94, 112), RGB(183, 94, 96))
        assertEquals(0, ArtworkPalette.mostVibrant(centers, listOf(3993, 90, 13)))

        val mutedCenters = listOf(RGB(8, 9, 68), RGB(253, 253, 163), RGB(161, 115, 135))
        val backdrop = RGB(32, 34, 76)
        assertEquals(
            backdrop,
            ArtworkPalette.muted(mutedCenters, listOf(3690, 381, 25), vibrant = 1, dominant = 0, backdrop = backdrop),
        )
        assertEquals(
            mutedCenters[1],
            ArtworkPalette.muted(mutedCenters, listOf(2043, 1473, 580), vibrant = 2, dominant = 0, backdrop = backdrop),
        )
        assertEquals(RGB(30, 50, 70), ArtworkPalette.average(listOf(RGB(20, 40, 60), RGB(40, 60, 80))))
        assertEquals("#FF0000", ArtworkPalette.hex(RGB(255, 0, 0)))
        assertEquals("#0000FF", ArtworkPalette.hex(RGB(0, 0, 255)))
        assertEquals("#E11D48", ThemeColors.fallback.vibrant)
        assertEquals("#6B7280", ThemeColors.fallback.muted)
        assertEquals("#1F2937", ThemeColors.fallback.backdrop)
    }

    @Test
    fun playlist_cover_uses_the_first_four_membership_tracks() {
        assertEquals(listOf("a"), PlaylistCover.fallbackKeys(listOf("", "a", "a", "b", "c", "d")))
        assertEquals(listOf("a", "b", "c", "d"), PlaylistCover.fallbackKeys(listOf("a", "b", "c", "d")))
        assertEquals(emptyList(), PlaylistCover.fallbackKeys(emptyList()))
        assertEquals(listOf("z"), PlaylistCover.fallbackKeys(listOf("z", "", "", "")))
    }
}
