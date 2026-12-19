package app.kompakt.cameraplus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile

/**
 * Security check-up 2026-11-12, OFF-6: a damaged or hostile card can't keep Import reading. The images are made by
 * tools/cards/make.sh (damage.py says what's wrong with each); point CARD_IMAGES at its out folder. Skipped without it.
 */
class CardDamageTest {
    private val dir = System.getenv("CARD_IMAGES")?.let(::File)

    private class Image(f: File) : BlockSource {
        private val raf = RandomAccessFile(f, "r")
        override val blockSize = 512
        var reads = 0L
        override fun read(lba: Long, count: Int, buf: ByteArray, off: Int) {
            reads += count
            val at = lba * blockSize
            // Past the end of the card reads as zeros, as a reader that answers anything would.
            java.util.Arrays.fill(buf, off, off + count * blockSize, 0)
            if (at < raf.length()) {
                raf.seek(at)
                raf.read(buf, off, minOf(count * blockSize.toLong(), raf.length() - at).toInt())
            }
        }
    }

    private val media: (String) -> Boolean = { n -> listOf(".jpg", ".mp4").any { n.endsWith(it, ignoreCase = true) } }

    /** The card's photos and videos by name, and how long it took. */
    private fun walk(name: String): Pair<List<String>, Long> {
        assumeTrue(dir != null && File(dir, name).exists())
        val began = System.currentTimeMillis()
        val volumes = CardFs.mount(Image(File(dir, name)))
        assertEquals(1, volumes.size)
        val found = CardReader.walk(volumes, began, keep = media).map { it.second.name }
        return found to System.currentTimeMillis() - began
    }

    @Test fun aGoodCardListsEverything() {
        val (found, _) = walk("FAT32.img")
        assertEquals(listOf("A long photo name with spaces.jpg", "P1000001.JPG", "P1000002.JPG", "P1000004.MP4", "frag.mp4", "spacer.jpg"),
            found.sorted())
    }

    @Test fun aFolderChainThatLoopsIsReadOnce() {
        val (found, ms) = walk("Loop.img")
        assertTrue("took $ms ms", ms < 5_000)
        assertEquals("each file once", found.size, found.toSet().size)
        assertTrue(found.containsAll(listOf("P1000001.JPG", "P1000004.MP4")))
    }

    @Test fun aFolderThatIsTheTopFolderAgainIsSkipped() {
        val (found, ms) = walk("Cycle.img")
        assertTrue("took $ms ms", ms < 5_000)
        assertEquals(found.size, found.toSet().size)
        assertTrue(found.contains("P1000004.MP4"))
    }

    @Test fun twoHundredFoldersThatAreAllTheTopFolder() {
        // Seven folders deep, 200 to a folder, this was more folders than Camera could ever finish.
        val (found, ms) = walk("FanOut.img")
        assertTrue("took $ms ms", ms < 5_000)
        assertEquals(found.size, found.toSet().size)
    }

    @Test fun aFolderClaimingATerabyteIsReadOnlyAsFarAsAFolderGoes() {
        assumeTrue(dir != null && File(dir, "ExFATHuge.img").exists())
        val image = Image(File(dir, "ExFATHuge.img"))
        val began = System.currentTimeMillis()
        val volumes = CardFs.mount(image)
        val found = CardReader.walk(volumes, began, keep = media)
        val ms = System.currentTimeMillis() - began
        assertTrue("took $ms ms", ms < 10_000)
        assertTrue("read ${image.reads} blocks", image.reads * 512 < 64L shl 20)
        assertTrue(found.any { it.second.name == "P1000004.MP4" })
    }

    @Test fun walkingStopsAtItsTimeLimit() {
        assumeTrue(dir != null && File(dir, "FAT32.img").exists())
        val volumes = CardFs.mount(Image(File(dir, "FAT32.img")))
        var t = 0L
        val found = CardReader.walk(volumes, 0L, now = { t.also { t += 60_000L } }, keep = media)
        assertTrue("stopped after two looks at the clock: $found", found.size < 6)
    }
}
