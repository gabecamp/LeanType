// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard

import android.content.SharedPreferences
import androidx.core.content.edit
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Learns where the user tends to tap each letter key, and shifts the touch area of that key accordingly.
 *
 * The offset of a key is a running average of (tap position - key center), as a fraction of the key size.
 * It only applies once enough taps were seen, and is limited to [MAX_OFFSET] so a few stray taps can't move a
 * key far. Landscape and portrait are learned separately because the key sizes and the way of holding differ.
 */
object TouchAdaptation {
    /** taps needed for a key before its touch area is moved */
    const val MIN_SAMPLES = 30
    /** largest shift of a touch area, as a fraction of the key width / height */
    const val MAX_OFFSET = 0.25f
    private const val MIN_RATE = 0.05f // how fast old taps are forgotten, once a key has many taps
    private const val SAVE_EVERY = 40
    private const val PREF_STATS = "adaptive_touch_stats"
    private const val LANDSCAPE_FLAG = 1 shl 30

    class Stat(val dx: Float, val dy: Float, val n: Int)

    @Volatile var enabled = false
        private set
    private val stats = ConcurrentHashMap<Int, Stat>()
    private var prefs: SharedPreferences? = null
    private var loaded = false
    private var unsaved = 0

    @Synchronized
    fun configure(prefs: SharedPreferences, enabled: Boolean) {
        this.prefs = prefs
        this.enabled = enabled
        if (enabled && !loaded) {
            loaded = true
            stats.putAll(parse(prefs.getString(PREF_STATS, null)))
        }
    }

    /** Forgets everything that was learned. */
    @Synchronized
    fun reset(prefs: SharedPreferences) {
        stats.clear()
        unsaved = 0
        prefs.edit { remove(PREF_STATS) }
    }

    private fun id(code: Int, landscape: Boolean) = if (landscape) code or LANDSCAPE_FLAG else code

    /** Horizontal shift in px of the touch area of [key], 0 if not enabled or not learned yet. */
    fun offsetX(key: Key, landscape: Boolean): Int {
        if (!enabled) return 0
        val s = stats[id(key.code, landscape)] ?: return 0
        return if (s.n < MIN_SAMPLES) 0 else (s.dx * key.width).toInt()
    }

    fun offsetY(key: Key, landscape: Boolean): Int {
        if (!enabled) return 0
        val s = stats[id(key.code, landscape)] ?: return 0
        return if (s.n < MIN_SAMPLES) 0 else (s.dy * key.height).toInt()
    }

    /** Remembers a tap (in keyboard coordinates) that was typed as [key]. Only letter keys are learned. */
    fun record(key: Key, touchX: Int, touchY: Int, landscape: Boolean) {
        if (!enabled || key.width <= 0 || key.height <= 0 || !Character.isLetter(key.code)) return
        val nx = (touchX - (key.x + key.width / 2f)) / key.width
        val ny = (touchY - (key.y + key.height / 2f)) / key.height
        if (abs(nx) > 0.5f || abs(ny) > 0.5f) return // not on the key, can't be a real tap for it
        update(id(key.code, landscape), nx, ny)
        val p = prefs ?: return
        synchronized(this) {
            if (++unsaved < SAVE_EVERY) return
            unsaved = 0
            p.edit { putString(PREF_STATS, serialize(stats)) }
        }
    }

    internal fun update(id: Int, nx: Float, ny: Float) {
        val old = stats[id]
        stats[id] = if (old == null) {
            Stat(nx.coerceIn(-MAX_OFFSET, MAX_OFFSET), ny.coerceIn(-MAX_OFFSET, MAX_OFFSET), 1)
        } else {
            // plain average for the first taps, then a running average
            val rate = max(MIN_RATE, 1f / (old.n + 1))
            Stat(
                (old.dx + (nx - old.dx) * rate).coerceIn(-MAX_OFFSET, MAX_OFFSET),
                (old.dy + (ny - old.dy) * rate).coerceIn(-MAX_OFFSET, MAX_OFFSET),
                min(old.n + 1, 1_000_000)
            )
        }
    }

    internal fun clearForTest() { stats.clear(); loaded = false; unsaved = 0; prefs = null }
    internal fun statFor(id: Int): Stat? = stats[id]

    internal fun serialize(map: Map<Int, Stat>): String =
        map.entries.joinToString(";") { "${it.key},${it.value.dx},${it.value.dy},${it.value.n}" }

    internal fun parse(s: String?): Map<Int, Stat> {
        if (s.isNullOrBlank()) return emptyMap()
        val result = HashMap<Int, Stat>()
        for (part in s.split(";")) {
            val f = part.split(",")
            if (f.size != 4) continue
            val id = f[0].toIntOrNull() ?: continue
            val dx = f[1].toFloatOrNull() ?: continue
            val dy = f[2].toFloatOrNull() ?: continue
            val n = f[3].toIntOrNull() ?: continue
            if (dx.isNaN() || dy.isNaN() || n < 0) continue
            result[id] = Stat(dx.coerceIn(-MAX_OFFSET, MAX_OFFSET), dy.coerceIn(-MAX_OFFSET, MAX_OFFSET), n)
        }
        return result
    }
}
