package com.nuvio.tv.ui.brand

import com.nuvio.tv.R
import com.nuvio.tv.domain.model.ScoutCelebrationMode
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class SeasonalIntroPolicyTest {
    @Test fun newYearUsesPlainWordmarkWithoutChangingCelebrationDecorations() {
        val edition = requireNotNull(SignatureEditions.resolve("new_year"))
        assertEquals(R.drawable.danplus_signature_base_candidate, edition.complete)
        assertEquals(R.drawable.danplus_signature_base_candidate, SignatureEditions.introDrawable("new_year"))
        assertEquals(R.raw.danplus_signature_new_year_intro, edition.sound)
        assertEquals(R.drawable.danplus_home_recreated_new_year_footer, edition.footer)
        assertEquals(R.drawable.danplus_home_recreated_new_year_focus, edition.focusFrame)
        assertEquals(R.drawable.danplus_signature_christmas_complete, SignatureEditions.introDrawable("christmas"))
        assertEquals(R.drawable.danplus_signature_carnival_br_complete, SignatureEditions.introDrawable("carnival_br"))
        assertEquals(R.drawable.danplus_signature_easter_complete, SignatureEditions.introDrawable("easter"))
        assertEquals(R.drawable.danplus_signature_festa_junina_complete, SignatureEditions.introDrawable("festa_junina"))
        assertEquals(R.drawable.danplus_signature_valentines_br_complete, SignatureEditions.introDrawable("valentines_br"))
        assertEquals(R.drawable.danplus_signature_halloween_complete, SignatureEditions.introDrawable("halloween"))
    }

    @Test fun seasonalSoundFitsNominalEntryWithoutChangingOriginalTiming() {
        assertEquals(1_880L, DanPlusIntroTimeline.HoldMs)
        assertEquals(560L, DanPlusIntroTimeline.ExitMs)
        assertEquals(DanPlusIntroTimeline.HoldMs, DanPlusIntroTimeline.holdMs(null, true))
        assertEquals(DanPlusIntroTimeline.HoldMs, DanPlusIntroTimeline.holdMs("unknown", true))
        for (theme in SignatureEditions.themes) {
            assertEquals(DanPlusIntroTimeline.HoldMs, DanPlusIntroTimeline.holdMs(theme, false))
            val hold = DanPlusIntroTimeline.holdMs(theme, true)
            assertEquals(2_745L, hold)
            assertTrue(hold + DanPlusIntroTimeline.ExitMs >=
                DanPlusIntroTimeline.AudioStartMs + 45L + DanPlusIntroTimeline.SeasonalAudioDurationMs)
        }
    }

    @Test fun approvedCueEnvelopesAreBoundedAndCoverEveryEdition() {
        val expected = mapOf(
            "christmas" to longArrayOf(600, 1300),
            "new_year" to longArrayOf(500, 1200, 1400),
            "carnival_br" to longArrayOf(500, 900, 1200),
            "easter" to longArrayOf(100, 600, 1200, 1800),
            "festa_junina" to longArrayOf(500, 900, 1400, 2100),
            "valentines_br" to longArrayOf(100, 1900, 2000),
            "halloween" to longArrayOf(200, 600, 800, 1000, 1200)
        )
        assertEquals(SignatureEditions.themes, expected.keys)
        for ((theme, cues) in expected) {
            assertArrayEquals(cues, SeasonalIntroPolicy.cues(theme))
            assertEquals(0f, SeasonalIntroPolicy.cuePulse(theme, -1), 0f)
            for (cue in cues) {
                assertEquals(1f, SeasonalIntroPolicy.cuePulse(theme, cue), 0f)
                assertTrue(cue <= DanPlusIntroTimeline.SeasonalAudioDurationMs)
            }
            for (ms in 0L..2500L step 25L) assertTrue(SeasonalIntroPolicy.cuePulse(theme, ms) in 0f..1f)
        }
        assertEquals(0f, SeasonalIntroPolicy.cuePulse("unknown", 100), 0f)
    }

    @Test fun onlyRegisteredEditionsReplaceTheOriginal() {
        val themes = listOf("christmas", "new_year", "valentines_br", "carnival_br", "easter", "festa_junina", "halloween")
        val approved = themes.associateWith { SignatureEdition(10, 11, sound = 12) }
        for (theme in themes) {
            assertEquals(12, SignatureEditions.sound(theme, 1, approved))
            assertEquals(1, SignatureEditions.sound(theme, 1, emptyMap()))
            assertNull(SignatureEditions.resolve(theme, mapOf(theme to SignatureEdition(10, 0))))
        }
        assertNull(SignatureEditions.resolve(null, approved))
        assertNull(SignatureEditions.resolve("unknown", approved))
    }

    @Test fun modesAndReducedMotionPreserveOriginal() {
        val date = LocalDate.of(2026, 12, 24)
        assertEquals("christmas", SeasonalIntroPolicy.theme(date, ScoutCelebrationMode.AUTOMATIC, false))
        assertNull(SeasonalIntroPolicy.theme(date, ScoutCelebrationMode.AUTOMATIC, true))
        assertNull(SeasonalIntroPolicy.theme(date, ScoutCelebrationMode.ORIGINAL, false))
        assertNull(SeasonalIntroPolicy.theme(date, ScoutCelebrationMode.DISABLED, false))
    }

    @Test fun seasonalFallbackUsesSameApprovedFullArtAsRenderer() {
        for (theme in SignatureEditions.themes) {
            assertEquals(requireNotNull(SignatureEditions.resolve(theme)?.complete),
                SignatureEditions.introDrawable(theme))
        }
        assertEquals(R.drawable.danplus_intro_logo, SignatureEditions.introDrawable(null))
        assertEquals(R.drawable.danplus_intro_logo, SignatureEditions.introDrawable("unknown"))
        assertEquals("christmas", SeasonalIntroPolicy.theme(
            LocalDate.of(2026, 12, 15), ScoutCelebrationMode.AUTOMATIC, false))
    }

    @Test fun neutralAndUnknownDatesHaveNoEffect() {
        assertNull(SeasonalIntroPolicy.theme(LocalDate.of(2026, 8, 1), ScoutCelebrationMode.AUTOMATIC, false))
        assertTrue(SeasonalIntroPolicy.colors(null).isEmpty())
        assertTrue(SeasonalIntroPolicy.colors("oscar").isEmpty())
    }

    @Test fun particlesStayOutsideLogoAndInsideScreen() {
        for (i in 0 until SeasonalIntroPolicy.PARTICLE_COUNT) {
            val x = SeasonalIntroPolicy.x(i)
            assertTrue(x in 20f..200f || x in 1080f..1260f)
            for (progress in listOf(-1f, 0f, .5f, 1f, 2f)) {
                assertTrue(SeasonalIntroPolicy.y(i, progress) in 0f..720f)
            }
        }
    }

    @Test fun paletteIsDefensiveCopy() {
        val colors = SeasonalIntroPolicy.colors("christmas")
        assertTrue(colors.isNotEmpty())
        val original = colors[0]
        colors[0] = 0
        assertEquals(original, SeasonalIntroPolicy.colors("christmas")[0])
    }

    @Test fun approvedCatalogContainsSevenRegisteredArtSets() {
        val themes = listOf("christmas", "new_year", "valentines_br", "carnival_br", "easter", "festa_junina", "halloween")
        assertTrue(SignatureEditions.available)
        val editions = themes.map { requireNotNull(SignatureEditions.resolve(it)) }
        assertEquals(themes.toSet(), SignatureEditions.themes)
        assertEquals(themes, editions.map(SignatureEditions::themeOf))
        assertNull(SignatureEditions.themeOf(SignatureEdition(10, 11)))
        assertEquals(7, editions.map { it.accessory }.distinct().size)
        assertEquals(7, editions.map { requireNotNull(it.complete) }.distinct().size)
        for ((theme, edition) in themes.zip(editions)) {
            assertTrue(edition.base > 0 && edition.accessory > 0)
            assertTrue((edition.footer ?: 0) > 0)
            assertTrue((edition.focusFrame ?: 0) > 0)
            assertEquals(theme in setOf("new_year", "valentines_br"), edition.accessoryBehind)
            assertTrue((edition.sound ?: 0) > 0)
            assertEquals(edition.sound, SignatureEditions.sound(theme, 777))
        }
        assertNull(SignatureEditions.resolve(null))
    }

    @Test fun approvedFramesRegisterThePosterOpeningWithoutStretchingCorners() {
        val resources = listOf(R.drawable.danplus_home_recreated_christmas_focus, R.drawable.danplus_home_recreated_new_year_focus, R.drawable.danplus_home_recreated_carnival_br_focus,
            R.drawable.danplus_home_approved_easter_focus,
            R.drawable.danplus_home_approved_festa_junina_focus,
            R.drawable.danplus_home_approved_valentines_br_focus,
            R.drawable.danplus_home_approved_halloween_focus)
        val themes = listOf("christmas", "new_year", "carnival_br", "easter", "festa_junina", "valentines_br", "halloween")
        for ((theme, id) in themes.zip(resources)) {
            assertEquals(id, SignatureEditions.resolve(theme)?.focusFrame)
            val spec = requireNotNull(com.nuvio.tv.ui.components.approvedFrameSpec(id))
            for (width in listOf(100, 160, 240, 320, 640)) {
                val layout = requireNotNull(com.nuvio.tv.ui.components.signatureFrameLayout(spec, width, width * 3 / 2))
                assertTrue(layout.dx.first() <= 0 && layout.dx.last() >= width)
                assertTrue(layout.dy.first() <= 0 && layout.dy.last() >= width * 3 / 2)
                assertTrue((0 until 3).all { layout.dx[it + 1] > layout.dx[it] && layout.dy[it + 1] > layout.dy[it] })
            }
            assertNull(com.nuvio.tv.ui.components.signatureFrameLayout(spec, 320, 180))
            assertNull(com.nuvio.tv.ui.components.signatureFrameLayout(spec, 0, 0))
        }
    }

    @Test fun approvedFootersKeepTheirExactResourcesAndBoundedSlices() {
        val expected = mapOf(
            "christmas" to R.drawable.danplus_home_recreated_christmas_footer,
            "new_year" to R.drawable.danplus_home_recreated_new_year_footer,
            "carnival_br" to R.drawable.danplus_home_recreated_carnival_br_footer,
            "easter" to R.drawable.danplus_home_approved_easter_footer,
            "festa_junina" to R.drawable.danplus_home_approved_festa_junina_footer,
            "valentines_br" to R.drawable.danplus_home_approved_valentines_br_footer,
            "halloween" to R.drawable.danplus_home_approved_halloween_footer
        )
        for ((theme, id) in expected) assertEquals(id, SignatureEditions.resolve(theme)?.footer)
        for (width in listOf(320, 640, 960, 1920)) {
            val layout = requireNotNull(com.nuvio.tv.ui.v2.appearance.signatureFooterLayout(1672, 201, width, 42))
            assertEquals(width, layout.target.last())
            assertTrue(layout.height in 1..42)
            assertTrue((0 until 5).all { layout.target[it + 1] > layout.target[it] })
        }
    }

    @Test fun approvedFootersRemoveOnlyTheirMeasuredBottomMarginAtOriginalScale() {
        val specs = listOf(
            R.drawable.danplus_home_recreated_christmas_footer to intArrayOf(983, 109, 9),
            R.drawable.danplus_home_recreated_new_year_footer to intArrayOf(965, 129, 8),
            R.drawable.danplus_home_recreated_carnival_br_footer to intArrayOf(976, 95, 8),
            R.drawable.danplus_home_approved_easter_footer to intArrayOf(1672, 201, 39),
            R.drawable.danplus_home_approved_festa_junina_footer to intArrayOf(1672, 163, 18),
            R.drawable.danplus_home_approved_valentines_br_footer to intArrayOf(1672, 201, 15),
            R.drawable.danplus_home_approved_halloween_footer to intArrayOf(1672, 171, 8)
        )
        for ((id, spec) in specs) {
            val (sw, sh, trim) = spec
            assertEquals(trim, com.nuvio.tv.ui.v2.appearance.signatureFooterBottomTrim(id, sw, sh))
            assertEquals(0, com.nuvio.tv.ui.v2.appearance.signatureFooterBottomTrim(id, sw + 1, sh))
            for (width in listOf(320, 640, 960, 1920, 3840)) {
                for (height in listOf(24, 42, 84)) {
                    val layout = requireNotNull(com.nuvio.tv.ui.v2.appearance.signatureFooterLayout(sw, sh, width, height))
                    val visible = com.nuvio.tv.ui.v2.appearance.signatureFooterVisibleHeight(sh, layout.height, trim)
                    assertTrue(visible in 1..layout.height)
                    assertTrue(kotlin.math.abs(visible.toDouble() - layout.height.toDouble() * (sh - trim) / sh) <= 1.0)
                    assertEquals(height, height - visible + visible)
                    assertEquals(width, layout.target.last())
                }
            }
        }
        assertEquals(0, com.nuvio.tv.ui.v2.appearance.signatureFooterBottomTrim(0, 100, 100))
        assertEquals(42, com.nuvio.tv.ui.v2.appearance.signatureFooterVisibleHeight(109, 42, 0))
        assertEquals(0, com.nuvio.tv.ui.v2.appearance.signatureFooterVisibleHeight(0, 42, 0))
    }

    @Test fun eachSeasonUsesItsExactAudioResourceAndNeutralUsesOriginal() {
        val expected = mapOf(
            "christmas" to R.raw.danplus_signature_christmas_intro,
            "new_year" to R.raw.danplus_signature_new_year_intro,
            "carnival_br" to R.raw.danplus_signature_carnival_br_intro,
            "easter" to R.raw.danplus_signature_easter_intro,
            "festa_junina" to R.raw.danplus_signature_festa_junina_intro,
            "valentines_br" to R.raw.danplus_signature_valentines_br_intro,
            "halloween" to R.raw.danplus_signature_halloween_intro
        )
        assertEquals(7, expected.values.toSet().size)
        for ((theme, resource) in expected) {
            assertEquals(resource, SignatureEditions.sound(theme, R.raw.danplus_intro_sound))
        }
        assertEquals(R.raw.danplus_intro_sound, SignatureEditions.sound(null, R.raw.danplus_intro_sound))
        assertEquals(R.raw.danplus_intro_sound, SignatureEditions.sound("unknown", R.raw.danplus_intro_sound))
        assertEquals(R.raw.danplus_intro_sound, SignatureEditions.sound("christmas", R.raw.danplus_intro_sound,
            mapOf("christmas" to SignatureEdition(10, 11, sound = 0))))
    }

    @Test fun gradientsAreOpaqueDistinctAndDefensive() {
        val themes = listOf("christmas", "new_year", "valentines_br", "carnival_br", "easter", "festa_junina", "halloween")
        val normal = SeasonalIntroPolicy.background(null)
        assertArrayEquals(intArrayOf(0xFF101C2C.toInt(), 0xFF070B19.toInt(), 0xFF020409.toInt()), normal)
        assertArrayEquals(normal, SeasonalIntroPolicy.background("unknown"))
        val backgrounds = themes.map { SeasonalIntroPolicy.background(it) }
        assertEquals(7, backgrounds.map { it.toList() }.distinct().size)
        for (gradient in backgrounds) {
            assertEquals(3, gradient.size)
            assertTrue(gradient.all { (it ushr 24) == 255 })
        }
        backgrounds.first()[0] = 0
        assertTrue(SeasonalIntroPolicy.background(themes.first())[0] != 0)
    }

}
