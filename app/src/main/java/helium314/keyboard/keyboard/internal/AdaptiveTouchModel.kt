// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.internal

import android.content.Context
import helium314.keyboard.keyboard.Key
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.DeviceProtectedUtils
import helium314.keyboard.latin.utils.Log
import java.io.File
import java.util.concurrent.Executors

/**
 * Learns where the user actually taps each letter key and moves that key's hitbox a little
 * toward it, so near-misses land on the intended key more often.
 *
 * How it learns: every letter tap on the main alphabet keyboard is buffered with its offset from
 * the key's centre. When a word is committed exactly as typed (no autocorrection, no backspace
 * while typing it, not gesture typed, not in incognito or password fields), its taps are known to
 * be the intended keys and are added to a slowly decaying per-key mean. A word that needed
 * correcting teaches nothing, because its taps may have hit the wrong key.
 *
 * How it applies: a key's hitbox is shifted by its learned mean offset, clamped to
 * [AdaptiveKeyStats.MAX_SHIFT] of the key's size, and ramped in only after enough samples. Only
 * letter keys move, and only onto other letter keys, so space, shift, delete and the like keep
 * every tap they get today. With no data, or with the setting off, hit detection is unchanged.
 *
 * Everything stays on the device, in one small file in the keyboard's own storage.
 */
object AdaptiveTouchModel {
    private const val TAG = "AdaptiveTouchModel"
    private const val FILE_NAME = "adaptive_touch.tsv"
    private const val MAX_PENDING = 64

    private class Tap(val layoutKey: String, val code: Int, val dx: Float, val dy: Float)

    // layoutKey -> (lowercase code -> stats)
    private val tables = HashMap<String, HashMap<Int, AdaptiveKeyStats>>()
    private val pending = ArrayList<Tap>()
    private var file: File? = null
    private var loaded = false
    private var dirty = false
    private val ioExecutor by lazy { Executors.newSingleThreadExecutor() }

    fun init(context: Context) {
        if (file != null) return
        file = File(DeviceProtectedUtils.getFilesDir(context), FILE_NAME)
    }

    private val isEnabled: Boolean
        get() = runCatching { Settings.getValues().mAdaptiveTouch }.getOrDefault(false)

    /** True if hitboxes on this keyboard may be adjusted. */
    fun isActiveFor(keyboard: Keyboard): Boolean = isEnabled && keyboard.mId.isAlphabetKeyboard

    fun isLearnable(key: Key): Boolean {
        if (key.isSpacer || key.width <= 0 || key.height <= 0) return false
        val code = key.code
        return code > 0 && Character.isLetter(code)
    }

    private fun layoutKey(keyboard: Keyboard): String =
        "${keyboard.mId.mSubtype.mainLayoutName}@${keyboard.mId.mWidth}"

    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        val f = file ?: return
        if (!f.exists()) return
        runCatching {
            f.forEachLine { line ->
                val parts = line.split('\t')
                if (parts.size != 5) return@forEachLine
                val code = parts[1].toIntOrNull() ?: return@forEachLine
                val stats = AdaptiveKeyStats.fromFields(parts[2], parts[3], parts[4]) ?: return@forEachLine
                tables.getOrPut(parts[0]) { HashMap() }[code] = stats
            }
        }.onFailure { Log.w(TAG, "could not read learned hitboxes", it) }
    }

    /**
     * Learned hitbox shift of [key] in pixels, as (x, y), or null when there is none.
     */
    fun offsetPx(keyboard: Keyboard, key: Key): IntArray? {
        if (!isLearnable(key)) return null
        ensureLoaded()
        val stats = tables[layoutKey(keyboard)]?.get(Character.toLowerCase(key.code)) ?: return null
        val ox = stats.appliedX()
        val oy = stats.appliedY()
        if (ox == 0f && oy == 0f) return null
        return intArrayOf(Math.round(ox * key.width), Math.round(oy * key.height))
    }

    /**
     * Picks the key for a touch at ([touchX], [touchY]) (keyboard coordinates) given the key the
     * unadjusted detection found. [inside] tests whether a point lies inside a key's own shape, so
     * hexagonal keys keep their hexagon.
     */
    fun adjustHitKey(
        keyboard: Keyboard,
        baseKey: Key?,
        touchX: Int,
        touchY: Int,
        inside: (Key, Int, Int) -> Boolean
    ): Key? {
        if (baseKey == null || !isActiveFor(keyboard) || !isLearnable(baseKey)) return baseKey
        ensureLoaded()
        val table = tables[layoutKey(keyboard)] ?: return baseKey
        if (table.isEmpty()) return baseKey

        var best: Key? = null
        var bestDistance = Float.MAX_VALUE
        for (key in keyboard.getNearestKeys(touchX, touchY)) {
            if (!isLearnable(key)) continue
            val stats = table[Character.toLowerCase(key.code)]
            val sx = touchX - Math.round((stats?.appliedX() ?: 0f) * key.width)
            val sy = touchY - Math.round((stats?.appliedY() ?: 0f) * key.height)
            if (!inside(key, sx, sy)) continue
            val nx = (sx - (key.x + key.width / 2f)) / key.width
            val ny = (sy - (key.y + key.height / 2f)) / key.height
            val distance = nx * nx + ny * ny
            if (distance < bestDistance) {
                bestDistance = distance
                best = key
            }
        }
        // if the shifted hitboxes leave a gap here, keep what plain detection found
        return best ?: baseKey
    }

    /**
     * Called for every key press that types a code on the main keyboard, before the code is
     * handled. [unreliable] marks a press whose key may not be the one aimed at, like a slide.
     */
    fun onKeyTyped(keyboard: Keyboard, key: Key, code: Int, touchX: Int, touchY: Int, unreliable: Boolean) {
        // non-letters (space, punctuation, shift) don't clear the word: a separator commits it
        // right after this call, and a digit or symbol inside a word stops it matching anyway
        if (code <= 0 || !Character.isLetter(code)) return
        if (!isActiveFor(keyboard) || !isLearnable(key) || unreliable) {
            pending.clear()
            return
        }
        val dx = (touchX - (key.x + key.width / 2f)) / key.width
        val dy = (touchY - (key.y + key.height / 2f)) / key.height
        if (pending.size >= MAX_PENDING) pending.removeAt(0)
        pending.add(Tap(layoutKey(keyboard), Character.toLowerCase(code), dx, dy))
    }

    /** Forget the taps of the word being typed, e.g. after a backspace or a cursor move. */
    fun clearPending() {
        pending.clear()
    }

    /**
     * Called when a word is committed. Learns from its taps only when it went in exactly as typed.
     */
    fun onWordCommitted(typedWord: String, committedWord: String, isBatchMode: Boolean, incognito: Boolean) {
        val taps = ArrayList(pending)
        pending.clear()
        if (!isEnabled || isBatchMode || incognito) return
        if (typedWord.isEmpty() || typedWord != committedWord) return
        val codes = ArrayList<Int>()
        var i = 0
        while (i < typedWord.length) {
            val cp = typedWord.codePointAt(i)
            codes.add(cp)
            i += Character.charCount(cp)
        }
        if (codes.size > taps.size) return
        val wordTaps = taps.subList(taps.size - codes.size, taps.size)
        for (j in codes.indices) {
            if (!Character.isLetter(codes[j])) return
            if (Character.toLowerCase(codes[j]) != wordTaps[j].code) return
        }
        ensureLoaded()
        for (tap in wordTaps) {
            val stats = tables.getOrPut(tap.layoutKey) { HashMap() }.getOrPut(tap.code) { AdaptiveKeyStats() }
            if (stats.add(tap.dx, tap.dy)) dirty = true
        }
    }

    /** Writes learned data if anything changed. Called when the keyboard is hidden. */
    fun saveIfDirty() {
        if (!dirty) return
        val f = file ?: return
        dirty = false
        val text = buildString {
            for ((layout, table) in tables) {
                for ((code, stats) in table) {
                    append(layout).append('\t').append(code).append('\t').append(stats.toFields()).append('\n')
                }
            }
        }
        ioExecutor.execute {
            runCatching {
                val tmp = File(f.parentFile, "$FILE_NAME.tmp")
                tmp.writeText(text)
                if (!tmp.renameTo(f)) {
                    f.writeText(text)
                    tmp.delete()
                }
            }.onFailure { Log.w(TAG, "could not save learned hitboxes", it) }
        }
    }

    /** Deletes everything learned so far. */
    fun reset(context: Context) {
        init(context)
        tables.clear()
        pending.clear()
        dirty = false
        loaded = true
        val f = file ?: return
        ioExecutor.execute { f.delete() }
    }

    /** Number of keys with learned data, for the settings summary. */
    fun learnedKeyCount(context: Context): Int {
        init(context)
        ensureLoaded()
        return tables.values.sumOf { table -> table.values.count { it.samples > 0 } }
    }
}
