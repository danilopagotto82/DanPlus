package com.nuvio.tv.ui.brand

import com.nuvio.tv.R
import com.nuvio.tv.core.scout.ScoutCelebrationPolicy
import com.nuvio.tv.domain.model.ScoutCelebrationMode
import java.time.LocalDate

/** Pure, bounded accents in the existing intro timeline. Never schedules another frame. */
internal object SeasonalIntroPolicy {
    const val PARTICLE_COUNT = 24
    private val palettes = mapOf(
        "christmas" to intArrayOf(0xFFE5F3FF.toInt(), 0xFFB9D5E6.toInt()),
        "new_year" to intArrayOf(0xFFF3E5AB.toInt(), 0xFFD4AF37.toInt()),
        "valentines_br" to intArrayOf(0xFFD990A5.toInt(), 0xFFF3E5AB.toInt()),
        "carnival_br" to intArrayOf(0xFF45BFA5.toInt(), 0xFFE7BD64.toInt(), 0xFFB99CE6.toInt()),
        "easter" to intArrayOf(0xFFC5A6E5.toInt(), 0xFFB7D9A3.toInt()),
        "festa_junina" to intArrayOf(0xFFEBB969.toInt(), 0xFFD88771.toInt()),
        "halloween" to intArrayOf(0xFFE0A45C.toInt(), 0xFFB99CE6.toInt())
    )
    fun theme(today: LocalDate, mode: ScoutCelebrationMode, reducedMotion: Boolean): String? =
        if (reducedMotion) null else ScoutCelebrationPolicy.theme(today, mode, SignatureEditions.themes)

    fun colors(theme: String?): IntArray = palettes[theme]?.copyOf() ?: intArrayOf()

    // Local radial gradients: no background images, network or additional frame scheduling.
    private val backgrounds = mapOf(
        "christmas" to intArrayOf(0xFF233C52.toInt(), 0xFF142536.toInt(), 0xFF030810.toInt()),
        "new_year" to intArrayOf(0xFF51432A.toInt(), 0xFF292522.toInt(), 0xFF070B19.toInt()),
        "carnival_br" to intArrayOf(0xFF492747.toInt(), 0xFF291629.toInt(), 0xFF100716.toInt()),
        "easter" to intArrayOf(0xFF483955.toInt(), 0xFF2B2335.toInt(), 0xFF0C0914.toInt()),
        "festa_junina" to intArrayOf(0xFF50331C.toInt(), 0xFF2D1D10.toInt(), 0xFF100905.toInt()),
        "valentines_br" to intArrayOf(0xFF501E35.toInt(), 0xFF2E1321.toInt(), 0xFF110609.toInt()),
        "halloween" to intArrayOf(0xFF36234E.toInt(), 0xFF20152F.toInt(), 0xFF080410.toInt())
    )
    private val normalBackground = intArrayOf(0xFF101C2C.toInt(), 0xFF070B19.toInt(), 0xFF020409.toInt())
    fun background(theme: String?): IntArray =
        (backgrounds[theme] ?: normalBackground).copyOf()



    // Cue positions (milliseconds relative to the WAV start), from the approved studio receipt.
    // Keep immutable timing data local; no playback/network queries or per-frame allocation.
    private val cueTimes = mapOf(
        "christmas" to longArrayOf(600, 1300),
        "new_year" to longArrayOf(500, 1200, 1400),
        "carnival_br" to longArrayOf(500, 900, 1200),
        "easter" to longArrayOf(100, 600, 1200, 1800),
        "festa_junina" to longArrayOf(500, 900, 1400, 2100),
        "valentines_br" to longArrayOf(100, 1900, 2000),
        "halloween" to longArrayOf(200, 600, 800, 1000, 1200)
    )

    internal fun cues(theme: String?): LongArray = cueTimes[theme]?.copyOf() ?: longArrayOf()

    internal fun cuePulse(theme: String?, audioElapsedMs: Long): Float {
        if (audioElapsedMs < 0L) return 0f
        val times = cueTimes[theme] ?: return 0f
        var pulse = 0f
        for (cue in times) {
            val offset = audioElapsedMs - cue
            // A soft asymmetric envelope, not a hard full-screen flash.
            val weight = if (offset < 0L) (1f + offset / 100f) else (1f - offset / 260f)
            pulse = maxOf(pulse, weight.coerceIn(0f, 1f))
        }
        return pulse * pulse * (3f - 2f * pulse)
    }

    // Outside the central logo safe area (224..1056). Deterministic and allocation-free.
    fun x(i: Int): Float {
        val inset = 30f + (i * 53 % 145)
        return if (i % 2 == 0) inset else 1280f - inset
    }

    fun y(i: Int, progress: Float): Float =
        30f + (i * 67 % 560) + progress.coerceIn(0f, 1f) * 80f
}

/** Only approved local resources may enter this catalog. Overlay canvas has the same
 * transparent 3:1 registration as the base, including the approved safe margins. */
internal data class SignatureEdition(
    val base: Int, val accessory: Int, val sound: Int? = null,
    val footer: Int? = null, val focusFrame: Int? = null,
    val accessoryBehind: Boolean = false,
    val complete: Int? = null
)

internal object SignatureEditions {
    // User-approved original accessories; derived registration is subject to device visual acceptance.
    // Final Cut: seven selected seasonal soundtracks, conditional license documentation.
    private val approved = mapOf(
        "christmas" to SignatureEdition(R.drawable.danplus_signature_base_candidate,
            R.drawable.danplus_signature_christmas_accessory, sound = R.raw.danplus_signature_christmas_intro, footer = R.drawable.danplus_home_recreated_christmas_footer,
            focusFrame = R.drawable.danplus_home_recreated_christmas_focus, complete = R.drawable.danplus_signature_christmas_complete),
        "new_year" to SignatureEdition(R.drawable.danplus_signature_base_candidate,
            R.drawable.danplus_signature_new_year_accessory, sound = R.raw.danplus_signature_new_year_intro, footer = R.drawable.danplus_home_recreated_new_year_footer,
            // Owner requested the plain wordmark: no glasses or haze. Keep the original artwork archived.
            focusFrame = R.drawable.danplus_home_recreated_new_year_focus, complete = R.drawable.danplus_signature_base_candidate, accessoryBehind = true),
        "carnival_br" to SignatureEdition(R.drawable.danplus_signature_base_candidate,
            R.drawable.danplus_signature_carnival_br_accessory, sound = R.raw.danplus_signature_carnival_br_intro, footer = R.drawable.danplus_home_recreated_carnival_br_footer,
            focusFrame = R.drawable.danplus_home_recreated_carnival_br_focus, complete = R.drawable.danplus_signature_carnival_br_complete),
        "easter" to SignatureEdition(R.drawable.danplus_signature_base_candidate,
            R.drawable.danplus_signature_easter_accessory, sound = R.raw.danplus_signature_easter_intro, footer = R.drawable.danplus_home_approved_easter_footer,
            focusFrame = R.drawable.danplus_home_approved_easter_focus, complete = R.drawable.danplus_signature_easter_complete),
        "festa_junina" to SignatureEdition(R.drawable.danplus_signature_base_candidate,
            R.drawable.danplus_signature_festa_junina_accessory, sound = R.raw.danplus_signature_festa_junina_intro, footer = R.drawable.danplus_home_approved_festa_junina_footer,
            focusFrame = R.drawable.danplus_home_approved_festa_junina_focus, complete = R.drawable.danplus_signature_festa_junina_complete),
        "valentines_br" to SignatureEdition(R.drawable.danplus_signature_base_candidate,
            R.drawable.danplus_signature_valentines_br_accessory, sound = R.raw.danplus_signature_valentines_br_intro, footer = R.drawable.danplus_home_approved_valentines_br_footer,
            focusFrame = R.drawable.danplus_home_approved_valentines_br_focus, complete = R.drawable.danplus_signature_valentines_br_complete, accessoryBehind = true),
        "halloween" to SignatureEdition(R.drawable.danplus_signature_base_candidate,
            R.drawable.danplus_signature_halloween_accessory, sound = R.raw.danplus_signature_halloween_intro, footer = R.drawable.danplus_home_approved_halloween_footer,
            focusFrame = R.drawable.danplus_home_approved_halloween_focus, complete = R.drawable.danplus_signature_halloween_complete)
    )

    fun resolve(theme: String?, catalog: Map<String, SignatureEdition> = approved): SignatureEdition? {
        if (theme == null || SeasonalIntroPolicy.colors(theme).isEmpty()) return null
        return catalog[theme]?.takeIf { it.base > 0 && it.accessory > 0 }
    }

    fun sound(theme: String?, original: Int, catalog: Map<String, SignatureEdition> = approved): Int =
        resolve(theme, catalog)?.sound?.takeIf { it > 0 } ?: original

    // Both the SurfaceView and its Compose fallback use this exact resource.
    fun introDrawable(theme: String?): Int =
        resolve(theme)?.complete?.takeIf { it > 0 } ?: R.drawable.danplus_intro_logo

    val themes: Set<String> get() = approved.keys.toSet()

    fun themeOf(edition: SignatureEdition): String? =
        approved.entries.singleOrNull { it.value == edition }?.key

    val available get() = approved.isNotEmpty()
}
