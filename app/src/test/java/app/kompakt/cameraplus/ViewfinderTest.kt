package app.kompakt.cameraplus

import app.kompakt.cameraplus.ui.Viewfinder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewfinderTest {
    private fun counts(vararg pairs: Pair<Int, Int>) = IntArray(256).also { c -> pairs.forEach { (v, n) -> c[v] += n } }

    @Test fun aDimRoomIsStretchedToBlackAndWhite() {
        // Most of the picture between 20 and 90: the stretch should start and end there.
        val c = counts(20 to 100, 40 to 400, 60 to 300, 90 to 200)
        val l = Viewfinder.levels(c, 1000)
        assertEquals(20, l.low)
        assertEquals(90, l.high)
    }

    @Test fun aFewHighlightsDontHoldItBack() {
        // 1% of very bright pixels (a lamp) are let go, so the room still fills the range.
        val c = counts(30 to 495, 110 to 495, 250 to 10)
        val l = Viewfinder.levels(c, 1000)
        assertEquals(110, l.high)
    }

    @Test fun aFlatSceneIsntStretchedIntoNoise() {
        val l = Viewfinder.levels(counts(128 to 1000), 1000)
        assertTrue(l.high - l.low >= 64)
    }
}
