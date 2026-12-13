// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.internal

import java.util.Locale
import kotlin.math.abs

/**
 * Running mean of where one key is tapped, as offsets from its centre in fractions of the key's
 * width and height. Plain Kotlin with no Android parts, so it can be unit tested.
 */
class AdaptiveKeyStats(
    samples: Int = 0,
    meanX: Float = 0f,
    meanY: Float = 0f
) {
    var samples: Int = samples
        private set
    var meanX: Float = meanX
        private set
    var meanY: Float = meanY
        private set

    /**
     * Adds one confirmed tap. Taps far from the key centre are ignored, since they are more likely
     * a slide or a stray touch than the user's normal aim. Returns true if the tap was used.
     */
    fun add(dx: Float, dy: Float): Boolean {
        if (dx.isNaN() || dy.isNaN() || abs(dx) > OUTLIER || abs(dy) > OUTLIER) return false
        if (samples < Int.MAX_VALUE) samples++
        // a true mean for the first taps, then an exponential decay so old habits fade
        val alpha = maxOf(1f / samples, MIN_ALPHA)
        meanX += alpha * (dx - meanX)
        meanY += alpha * (dy - meanY)
        return true
    }

    /** How much of the mean is applied: nothing before [MIN_SAMPLES], all of it after [FULL_SAMPLES]. */
    fun confidence(): Float =
        ((samples - MIN_SAMPLES).toFloat() / (FULL_SAMPLES - MIN_SAMPLES)).coerceIn(0f, 1f)

    fun appliedX(): Float = applied(meanX)
    fun appliedY(): Float = applied(meanY)

    private fun applied(mean: Float): Float {
        val c = confidence()
        if (c == 0f || mean == 0f) return 0f
        return (mean * c).coerceIn(-MAX_SHIFT, MAX_SHIFT)
    }

    fun toFields(): String = String.format(Locale.ROOT, "%d\t%.5f\t%.5f", samples, meanX, meanY)

    companion object {
        /** Largest hitbox shift, as a fraction of the key's width or height. */
        const val MAX_SHIFT = 0.25f
        /** Taps further than this from the centre (in key sizes) are not learned from. */
        const val OUTLIER = 0.75f
        /** Weight of a new tap once a key has many: about the last 20 taps matter most. */
        const val MIN_ALPHA = 0.05f
        const val MIN_SAMPLES = 8
        const val FULL_SAMPLES = 40

        fun fromFields(samples: String, meanX: String, meanY: String): AdaptiveKeyStats? {
            val n = samples.toIntOrNull() ?: return null
            val x = meanX.toFloatOrNull() ?: return null
            val y = meanY.toFloatOrNull() ?: return null
            if (n < 0 || x.isNaN() || y.isNaN()) return null
            return AdaptiveKeyStats(n, x.coerceIn(-OUTLIER, OUTLIER), y.coerceIn(-OUTLIER, OUTLIER))
        }
    }
}
