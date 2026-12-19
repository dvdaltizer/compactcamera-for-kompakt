package app.kompakt.cameraplus.ui

import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import androidx.camera.core.ImageProxy
import androidx.camera.view.PreviewView

/**
 * The live picture made for E Ink. The Kompakt's panel shows a camera's dim, low-contrast picture as dark mush, so the
 * viewfinder (only the viewfinder: photos and videos are saved untouched) is shown in grey, stretched so the scene's
 * darkest and brightest parts reach black and white. In Photo the stretch follows the scene, measured from the small
 * analysis frames a few times a second; in Video, which has none, from a small copy of the viewfinder's own picture.
 */
object Viewfinder {
    /** The levels to stretch between, 0–255; the picture's darkest 2% and brightest 2% are let go. */
    data class Levels(val low: Int, val high: Int)

    val fixed = Levels(12, 215)

    /** Darkest and brightest of a small picture of the viewfinder (Video, which has no analysis frames). */
    fun measure(b: android.graphics.Bitmap): Levels {
        val px = IntArray(b.width * b.height)
        b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        val counts = IntArray(256)
        for (c in px) counts[((c shr 16 and 0xFF) * 299 + (c shr 8 and 0xFF) * 587 + (c and 0xFF) * 114) / 1000]++
        return levels(counts, px.size)
    }

    /** Darkest and brightest of a frame's brightness plane, from a sparse sample (about 5,000 of its pixels). */
    fun measure(image: ImageProxy): Levels {
        val plane = image.planes[0]
        val buffer = plane.buffer
        val stride = plane.rowStride
        val counts = IntArray(256)
        var n = 0
        var y = 0
        while (y < image.height) {
            var x = 0
            while (x < image.width) {
                val i = y * stride + x
                if (i < buffer.limit()) { counts[buffer.get(i).toInt() and 0xFF]++; n++ }
                x += 8
            }
            y += 8
        }
        return levels(counts, n)
    }

    /** The 2nd and 98th percentiles of [counts], kept at least 64 apart so a flat scene isn't stretched into noise. */
    internal fun levels(counts: IntArray, n: Int): Levels {
        if (n == 0) return fixed
        var acc = 0
        var low = 0
        while (low < 255 && acc + counts[low] < n * 0.02) { acc += counts[low]; low++ }
        acc = 0
        var high = 255
        while (high > 0 && acc + counts[high] < n * 0.02) { acc += counts[high]; high-- }
        if (high - low < 64) {
            val mid = (high + low) / 2
            low = (mid - 32).coerceIn(0, 191)
            high = low + 64
        }
        return Levels(low, high)
    }

    /** Grey, stretched from [l]'s low to black and high to white. */
    internal fun matrix(l: Levels): ColorMatrix {
        val a = 255f / (l.high - l.low).coerceAtLeast(1)
        val off = -a * l.low
        val r = 0.299f * a
        val g = 0.587f * a
        val b = 0.114f * a
        return ColorMatrix(floatArrayOf(
            r, g, b, 0f, off,
            r, g, b, 0f, off,
            r, g, b, 0f, off,
            0f, 0f, 0f, 1f, 0f,
        ))
    }

    /** Applies [l] to the preview's TextureView (PreviewView in its compatible mode draws through one). */
    fun apply(view: PreviewView, l: Levels) {
        val paint = Paint().apply { colorFilter = ColorMatrixColorFilter(matrix(l)) }
        view.tag = paint
        for (i in 0 until view.childCount) (view.getChildAt(i) as? TextureView)?.setLayerPaint(paint)
    }

    /** Gives each TextureView [view] makes later (a new one comes with each restart of its stream) the latest paint. */
    fun follow(view: PreviewView) {
        view.setOnHierarchyChangeListener(object : ViewGroup.OnHierarchyChangeListener {
            override fun onChildViewAdded(parent: View?, child: View?) { (child as? TextureView)?.setLayerPaint(view.tag as? Paint) }
            override fun onChildViewRemoved(parent: View?, child: View?) {}
        })
    }
}
