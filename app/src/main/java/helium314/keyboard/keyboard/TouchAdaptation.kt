// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard

import android.content.SharedPreferences
import android.os.SystemClock
import androidx.core.content.edit
import helium314.keyboard.latin.common.Constants
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Learns where the user tends to tap each letter key and the space key(s), and shifts the touch area of that key.
 *
 * The offset of a key is a running average of (tap position - key center), as a fraction of the key size.
 * It only applies once enough taps were seen, and is limited to [MAX_OFFSET] so a few stray taps can't move a
 * key far. Landscape and portrait are learned separately because the key sizes and the way of holding differ.
 *
 * A tap is only counted once the next key is pressed. If it is deleted right away it was a mistake, so it is
 * dropped (otherwise a key would learn to grow over its neighbour), and if the next tap is a key close to it,
 * the dropped tap is counted for that key instead, as that is where the user meant to tap.
 */
object TouchAdaptation {
    /** taps needed for a key before its touch area is moved */
    const val MIN_SAMPLES = 30
    /** largest shift of a touch area, as a fraction of the key width / height */
    const val MAX_OFFSET = 0.25f
    /** a single tap is counted as at most this far from the key center, as a fraction of the key size */
    private const val MAX_SAMPLE = 0.5f
    /** a deleted tap is credited to the next key if it was this close to its center, as a fraction of the key size */
    private const val MAX_CORRECTION_DISTANCE = 0.9f
    /** how soon a delete must follow a tap to count as a correction of it, and how soon the retyped key must follow */
    private const val DELETE_WITHIN_MS = 2000L
    private const val RETYPE_WITHIN_MS = 3000L
    private const val MIN_RATE = 0.05f // how fast old taps are forgotten, once a key has many taps
    private const val SAVE_EVERY = 40
    private const val PREF_STATS = "adaptive_touch_stats"
    private const val LANDSCAPE_FLAG = 1 shl 30
    private const val SLOT_SHIFT = 22 // space keys are told apart by where they are (left, center, right of the keyboard)

    class Stat(val dx: Float, val dy: Float, val n: Int)
    private class Tap(val id: Int, val nx: Float, val ny: Float, val touchX: Float, val touchY: Float, val time: Long)

    @Volatile var enabled = false
        private set
    /** how much larger the space keys of honeycomb layouts are, 0.15 = 15% */
    @Volatile var hexSpaceGrowth = 0f
    private val stats = ConcurrentHashMap<Int, Stat>()
    private var prefs: SharedPreferences? = null
    private var loaded = false
    private var unsaved = 0
    private var pending: Tap? = null
    private var corrected: Tap? = null
    private var correctedAt = 0L

    @Synchronized
    fun configure(prefs: SharedPreferences, enabled: Boolean) {
        this.prefs = prefs
        this.enabled = enabled
        if (!enabled) { pending = null; corrected = null }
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
        pending = null
        corrected = null
        prefs.edit { remove(PREF_STATS) }
    }

    private fun isLearnable(key: Key) = Character.isLetter(key.code) || key.code == Constants.CODE_SPACE

    private fun id(key: Key, landscape: Boolean, keyboardWidth: Int): Int {
        var id = key.code
        if (key.code == Constants.CODE_SPACE && keyboardWidth > 0) {
            val slot = ((key.x + key.width / 2) * 3 / keyboardWidth).coerceIn(0, 2)
            id = id or (slot shl SLOT_SHIFT)
        }
        return if (landscape) id or LANDSCAPE_FLAG else id
    }

    /** Horizontal shift in px of the touch area of [key], 0 if not enabled or not learned yet. */
    fun offsetX(key: Key, landscape: Boolean, keyboardWidth: Int): Int {
        if (!enabled) return 0
        val s = stats[id(key, landscape, keyboardWidth)] ?: return 0
        return if (s.n < MIN_SAMPLES) 0 else (s.dx * key.width).toInt()
    }

    fun offsetY(key: Key, landscape: Boolean, keyboardWidth: Int): Int {
        if (!enabled) return 0
        val s = stats[id(key, landscape, keyboardWidth)] ?: return 0
        return if (s.n < MIN_SAMPLES) 0 else (s.dy * key.height).toInt()
    }

    /** Notes a tap (in keyboard coordinates) that was typed as [key]. Only letters and space are learned. */
    fun record(key: Key, touchX: Int, touchY: Int, landscape: Boolean, keyboardWidth: Int, now: Long = SystemClock.uptimeMillis()) {
        if (!enabled || key.width <= 0 || key.height <= 0 || !isLearnable(key)) return
        recordTap(
            id(key, landscape, keyboardWidth), key.x + key.width / 2f, key.y + key.height / 2f,
            key.width.toFloat(), key.height.toFloat(), touchX.toFloat(), touchY.toFloat(), now
        )
    }

    /** The delete key was pressed: the last tap, if it was just now, was a mistake. */
    @Synchronized
    fun onDelete(now: Long = SystemClock.uptimeMillis()) {
        if (!enabled) return
        val tap = pending ?: return
        pending = null
        if (now - tap.time <= DELETE_WITHIN_MS) {
            corrected = tap
            correctedAt = now
        } else {
            commit(tap) // deleted long after, that was not a correction of this tap
        }
    }

    @Synchronized
    internal fun recordTap(
        id: Int, centerX: Float, centerY: Float, width: Float, height: Float, touchX: Float, touchY: Float, now: Long
    ) {
        pending?.let { commit(it) }
        pending = null
        val nx = (touchX - centerX) / width
        val ny = (touchY - centerY) / height
        corrected?.let { c ->
            corrected = null
            // the user deleted the previous tap and then pressed this key: that tap was probably meant for this key
            if (now - correctedAt <= RETYPE_WITHIN_MS && c.id != id) {
                val cnx = (c.touchX - centerX) / width
                val cny = (c.touchY - centerY) / height
                if (abs(cnx) <= MAX_CORRECTION_DISTANCE && abs(cny) <= MAX_CORRECTION_DISTANCE) update(id, cnx, cny)
            }
        }
        if (abs(nx) > 0.5f || abs(ny) > 0.5f) return // not on the key, can't be a real tap for it
        pending = Tap(id, nx, ny, touchX, touchY, now)
    }

    private fun commit(tap: Tap) {
        update(tap.id, tap.nx, tap.ny)
        val p = prefs ?: return
        if (++unsaved < SAVE_EVERY) return
        unsaved = 0
        p.edit { putString(PREF_STATS, serialize(stats)) }
    }

    internal fun update(id: Int, rawNx: Float, rawNy: Float) {
        val nx = rawNx.coerceIn(-MAX_SAMPLE, MAX_SAMPLE)
        val ny = rawNy.coerceIn(-MAX_SAMPLE, MAX_SAMPLE)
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

    internal fun resetForTest(enabled: Boolean = true) {
        stats.clear(); loaded = false; unsaved = 0; prefs = null; pending = null; corrected = null
        this.enabled = enabled
        hexSpaceGrowth = 0f
    }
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
