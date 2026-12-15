package ai.openclaw.companion.server

import kotlin.math.roundToInt

/**
 * GET /screenshot?region=l,t,r,b: crop to part of the screen, and the headers that map image
 * pixels back to screen pixels. Pure Kotlin so it can be tested off the phone.
 *
 * Every screenshot answer carries X-Screen-*, X-Region, X-Image-* and X-Scale-X/Y, so a
 * point (ix, iy) in the image is the screen point
 *   x = regionLeft + ix * scaleX,  y = regionTop + iy * scaleY.
 */
object ScreenshotRegion {

    sealed class Parsed {
        data class Ok(val box: UiVisibility.Box) : Parsed()
        data class Error(val message: String) : Parsed()
    }

    /** null when [raw] is absent. The region is in screen pixels and is clipped to the screen. */
    fun parse(raw: String?, screenWidth: Int, screenHeight: Int): Parsed? {
        if (raw == null) return null
        val parts = raw.split(',').map { it.trim().toIntOrNull() }
        if (parts.size != 4 || parts.any { it == null }) {
            return Parsed.Error("region must be four whole numbers: left,top,right,bottom in screen pixels (e.g. region=0,0,540,1200).")
        }
        val (l, t, r, b) = parts.map { it!! }
        if (r <= l || b <= t) return Parsed.Error("region needs right > left and bottom > top, got $raw.")
        val box = UiVisibility.clip(UiVisibility.Box(l, t, r, b), screenWidth, screenHeight)
            ?: return Parsed.Error("region $raw is off the screen (${screenWidth}x$screenHeight).")
        return Parsed.Ok(box)
    }

    /** Where to cut the captured bitmap, and how big the image comes out. */
    data class Plan(
        val cropLeft: Int, val cropTop: Int, val cropWidth: Int, val cropHeight: Int,
        val outWidth: Int, val outHeight: Int
    )

    /**
     * [region] in screen pixels; the capture may be another size than the screen. [scale],
     * [width] and [height] size the output relative to the region, as they size a full screenshot.
     */
    fun plan(
        region: UiVisibility.Box,
        screenWidth: Int, screenHeight: Int,
        bitmapWidth: Int, bitmapHeight: Int,
        scale: Float?, width: Int?, height: Int?
    ): Plan {
        val fx = bitmapWidth.toDouble() / screenWidth
        val fy = bitmapHeight.toDouble() / screenHeight
        val left = (region.left * fx).roundToInt().coerceIn(0, bitmapWidth - 1)
        val top = (region.top * fy).roundToInt().coerceIn(0, bitmapHeight - 1)
        val right = (region.right * fx).roundToInt().coerceIn(left + 1, bitmapWidth)
        val bottom = (region.bottom * fy).roundToInt().coerceIn(top + 1, bitmapHeight)
        val regionW = region.right - region.left
        val regionH = region.bottom - region.top
        val (outW, outH) = when {
            width != null && height != null -> width to height
            width != null -> width to (regionH.toDouble() * width / regionW).roundToInt()
            height != null -> (regionW.toDouble() * height / regionH).roundToInt() to height
            scale != null -> (regionW * scale).roundToInt() to (regionH * scale).roundToInt()
            else -> (right - left) to (bottom - top)
        }
        return Plan(left, top, right - left, bottom - top, outW.coerceAtLeast(1), outH.coerceAtLeast(1))
    }

    fun headers(region: UiVisibility.Box, imageWidth: Int, imageHeight: Int, screenWidth: Int, screenHeight: Int): Map<String, String> {
        val sx = (region.right - region.left).toDouble() / imageWidth
        val sy = (region.bottom - region.top).toDouble() / imageHeight
        return linkedMapOf(
            "X-Screen-Width" to screenWidth.toString(),
            "X-Screen-Height" to screenHeight.toString(),
            "X-Region" to "${region.left},${region.top},${region.right},${region.bottom}",
            "X-Image-Width" to imageWidth.toString(),
            "X-Image-Height" to imageHeight.toString(),
            "X-Scale-X" to fmt(sx),
            "X-Scale-Y" to fmt(sy)
        )
    }

    private fun fmt(v: Double): String = String.format(java.util.Locale.ROOT, "%.4f", v).trimEnd('0').trimEnd('.')
}
