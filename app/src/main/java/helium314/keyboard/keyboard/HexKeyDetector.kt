package helium314.keyboard.keyboard

import helium314.keyboard.latin.common.Constants
import kotlin.math.abs

open class HexKeyDetector(
    keyHysteresisDistance: Float = 0.0f,
    keyHysteresisDistanceForSlidingModifier: Float = 0.0f
) : KeyDetector(keyHysteresisDistance, keyHysteresisDistanceForSlidingModifier) {

    override fun detectHitKey(x: Int, y: Int): Key? {
        val keyboard = getKeyboard() ?: return null
        if (!keyboard.isHexagonal) {
            return super.detectHitKey(x, y)
        }

        val touchX = getTouchX(x)
        val touchY = getTouchY(y)
        val nearestKeys = keyboard.getNearestKeys(touchX, touchY)

        // 1. Direct hit-test for non-hex keys (e.g. wide rectangular spacebar if any)
        for (key in nearestKeys) {
            if (isNonHexKey(key)) {
                if (key.isOnKey(touchX, touchY)) {
                    return key
                }
            }
        }

        // 1b. The space hexes are tapped far more than their neighbours, so their touch area is a bit larger than
        // the drawn hexagon, and wins over the neighbouring keys where they overlap
        val growth = TouchAdaptation.hexSpaceGrowth
        if (growth > 0f) {
            var spaceKey: Key? = null
            var spaceDist = Int.MAX_VALUE
            for (key in nearestKeys) {
                if (key.code != Constants.CODE_SPACE || key.isSpacer || isNonHexKey(key)) continue
                val tx = touchX - TouchAdaptation.offsetX(key, isLandscape, keyboardWidth)
                val ty = touchY - TouchAdaptation.offsetY(key, isLandscape, keyboardWidth)
                val cx = key.x + key.width / 2
                val cy = key.y + key.height / 2
                val w = (key.width * (1f + growth)).toInt()
                val h = (key.height * (1f + growth)).toInt()
                if (!isInsideHexagon(tx, ty, cx - w / 2, cy - h / 2, w, h)) continue
                val dist = (tx - cx) * (tx - cx) + (ty - cy) * (ty - cy)
                if (dist < spaceDist) {
                    spaceDist = dist
                    spaceKey = key
                }
            }
            if (spaceKey != null) return spaceKey
        }

        // 2. Exact inside-shape test for hexagonal & half-hexagonal keys
        var bestHexKey: Key? = null
        var minDistance = Int.MAX_VALUE

        for (key in nearestKeys) {
            if (key.isSpacer || isNonHexKey(key)) continue
            // the touch area of a key is shifted to where the user tends to tap it (see TouchAdaptation)
            val keyTouchX = touchX - TouchAdaptation.offsetX(key, isLandscape, keyboardWidth)
            val keyTouchY = touchY - TouchAdaptation.offsetY(key, isLandscape, keyboardWidth)
            val cx = key.x + key.width / 2
            val cy = key.y + key.height / 2
            val dx = keyTouchX - cx
            val dy = keyTouchY - cy
            val dist = dx * dx + dy * dy

            if (isInsideKey(keyTouchX, keyTouchY, key)) {
                if (dist < minDistance) {
                    minDistance = dist
                    bestHexKey = key
                }
            }
        }

        if (bestHexKey != null) return bestHexKey

        // 3. Fallback: find nearest hex key by center distance among candidate keys
        for (key in nearestKeys) {
            if (key.isSpacer || isNonHexKey(key)) continue
            val cx = key.x + key.width / 2
            val cy = key.y + key.height / 2
            val dx = touchX - TouchAdaptation.offsetX(key, isLandscape, keyboardWidth) - cx
            val dy = touchY - TouchAdaptation.offsetY(key, isLandscape, keyboardWidth) - cy
            val dist = dx * dx + dy * dy
            val maxAllowedDist = (key.width * 1.1f) * (key.width * 1.1f)
            if (dist < minDistance && dist <= maxAllowedDist) {
                minDistance = dist
                bestHexKey = key
            }
        }

        return bestHexKey ?: super.detectHitKey(x, y)
    }

    private fun isNonHexKey(key: Key): Boolean {
        return (key.code == Constants.CODE_SPACE || key.backgroundType == Key.BACKGROUND_TYPE_SPACEBAR) && key.width > key.height * 1.4f
    }

    private fun isInsideKey(px: Int, py: Int, key: Key): Boolean {
        val lx = (px - key.x).toFloat()
        val ly = (py - key.y).toFloat()
        val w = key.width.toFloat()
        val h = key.height.toFloat()

        if (lx < 0 || lx > w || ly < 0 || ly > h) return false

        val qh = h / 4f
        return when (key.hexVariant) {
            HexVariant.HALF_LEFT -> {
                // Flat left edge, pointy right vertices (Shift)
                if (ly < qh) lx <= w * (ly / qh)
                else if (ly > h - qh) lx <= w * ((h - ly) / qh)
                else true
            }
            HexVariant.HALF_RIGHT -> {
                // Pointy left vertices, flat right edge (Delete)
                if (ly < qh) lx >= w * (1f - ly / qh)
                else if (ly > h - qh) lx >= w * (1f - (h - ly) / qh)
                else true
            }
            else -> {
                isInsideHexagon(px, py, key.x, key.y, key.width, key.height)
            }
        }
    }

    private fun isInsideHexagon(px: Int, py: Int, keyX: Int, keyY: Int, width: Int, height: Int): Boolean {
        val cx = keyX + width / 2
        val cy = keyY + height / 2
        val dx = abs(px - cx)
        val dy = abs(py - cy)
        if (dx > width / 2 || dy > height / 2) return false
        return dx * height + 2 * dy * width <= width * height
    }
}
