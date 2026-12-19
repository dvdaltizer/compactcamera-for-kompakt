package app.kompakt.cameraplus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest

/**
 * The card reader's FAT32 and exFAT reading, against card images formatted by macOS (`diskutil eraseDisk … MBRFormat`)
 * with photos in DCIM, a long name, a video in a deeper folder and a file written in two pieces. Point CARD_IMAGES at
 * the folder holding FAT32.img, ExFAT.img and src/ (the files that were copied on); skipped without it.
 */
class CardFsTest {
    private val dir = System.getenv("CARD_IMAGES")?.let(::File)

    private class Image(f: File) : BlockSource {
        private val raf = RandomAccessFile(f, "r")
        override val blockSize = 512
        override fun read(lba: Long, count: Int, buf: ByteArray, off: Int) {
            raf.seek(lba * blockSize)
            raf.readFully(buf, off, count * blockSize)
        }
    }

    private fun md5(b: ByteArray) = MessageDigest.getInstance("MD5").digest(b).joinToString("") { "%02x".format(it) }

    private fun check(name: String) {
        assumeTrue(dir != null && File(dir, name).exists())
        val volumes = CardFs.mount(Image(File(dir, name)))
        assertEquals(1, volumes.size)
        val fs = volumes[0]
        assertEquals("LUMIX", fs.label)
        val found = mutableMapOf<String, CardFs.Entry>()
        fun visit(d: CardFs.Entry, path: String) {
            for (e in fs.list(d)) {
                if (e.name.startsWith(".")) continue
                if (e.dir) visit(e, "$path${e.name}/") else found["$path${e.name}"] = e
            }
        }
        visit(fs.root, "")
        val src = File(dir, "src")
        val want = mapOf(
            "DCIM/100_PANA/P1000001.JPG" to "P1000001.JPG",
            "DCIM/100_PANA/P1000002.JPG" to "P1000002.JPG",
            "DCIM/A long photo name with spaces.jpg" to "A long photo name with spaces.jpg",
            "PRIVATE/AVCHD/P1000004.MP4" to "P1000004.MP4",
            "DCIM/frag.mp4" to "P1000004.MP4",
            "DCIM/spacer.jpg" to "P1000002.JPG",
        )
        for ((path, original) in want) {
            val e = found[path] ?: error("$name: $path not found in ${found.keys}")
            val bytes = File(src, original).readBytes()
            assertEquals(path, bytes.size.toLong(), e.size)
            // Read in odd-sized pieces, as thumbnails and copies do.
            val out = ByteArray(e.size.toInt())
            var pos = 0
            var piece = 777
            while (pos < out.size) {
                val n = fs.readAt(e, pos.toLong(), out, pos, minOf(piece, out.size - pos))
                assertTrue(n > 0)
                pos += n
                piece = if (piece > 300_000) 777 else piece * 3
            }
            assertEquals("$name $path", md5(bytes), md5(out))
            assertTrue("$name $path date", e.modified > 1_700_000_000_000L)
        }
    }

    @Test fun fat32() = check("FAT32.img")
    @Test fun exfat() = check("ExFAT.img")
}
