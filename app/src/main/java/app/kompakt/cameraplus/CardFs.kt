package app.kompakt.cameraplus

import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Reading a memory card's files ourselves, block by block, for a card reader Android won't let apps see (Import's
 * card reader path, see CardReader.kt). Read only. Cameras format cards as FAT32 (up to 32 GB, SDHC), exFAT (SDXC,
 * 64 GB and up) or, for small old cards, FAT16; the card has an MBR or GPT partition table, or none.
 * Plain Kotlin, so the tests read real disk images made on the Mac.
 */

/** Where the blocks come from: the USB card reader, or a disk image in the tests. */
interface BlockSource {
    val blockSize: Int
    /** Reads [count] blocks from [lba] into [buf] at [off]. */
    fun read(lba: Long, count: Int, buf: ByteArray, off: Int)
}

/** Bytes at any position of a partition, with recent single blocks kept for the file system's own tables. */
class Bytes(private val src: BlockSource, private val base: Long) {
    private val bs = src.blockSize
    private val cache = object : LinkedHashMap<Long, ByteArray>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>?) = size > 512
    }

    private fun block(lba: Long): ByteArray = cache.getOrPut(lba) { ByteArray(bs).also { src.read(lba, 1, it, 0) } }

    /** Small reads (tables, folders), through the block cache. */
    fun small(pos: Long, len: Int): ByteArray {
        val out = ByteArray(len)
        var done = 0
        while (done < len) {
            val p = base + pos + done
            val b = block(p / bs)
            val at = (p % bs).toInt()
            val n = minOf(bs - at, len - done)
            System.arraycopy(b, at, out, done, n)
            done += n
        }
        return out
    }

    /** Large reads (a file's data), straight from the card when they line up with its blocks. */
    fun big(pos: Long, buf: ByteArray, off: Int, len: Int) {
        val p = base + pos
        if (p % bs == 0L && len % bs == 0) {
            var done = 0
            while (done < len) {
                val n = minOf(len - done, MOST_AT_ONCE)
                src.read((p + done) / bs, n / bs, buf, off + done)
                done += n
            }
        } else {
            val first = p / bs
            val last = (p + len - 1) / bs
            val tmp = ByteArray(((last - first + 1) * bs).toInt())
            var done = 0
            while (done < tmp.size) {
                val n = minOf(tmp.size - done, MOST_AT_ONCE)
                src.read(first + done / bs, n / bs, tmp, done)
                done += n
            }
            System.arraycopy(tmp, (p - first * bs).toInt(), buf, off, len)
        }
    }

    companion object { const val MOST_AT_ONCE = 1 shl 19 }
}

internal fun u16(b: ByteArray, at: Int) = (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)
internal fun u32(b: ByteArray, at: Int) = u16(b, at).toLong() or (u16(b, at + 2).toLong() shl 16)
internal fun u64(b: ByteArray, at: Int) = u32(b, at) or (u32(b, at + 4) shl 32)

/** One card's file system: its folders and files, and their bytes. */
abstract class CardFs(protected val bytes: Bytes) {
    /** A file or folder. [cluster] is where its data starts; [contiguous] when exFAT says it's in one piece. */
    data class Entry(val name: String, val dir: Boolean, val size: Long, val modified: Long,
                     val cluster: Long, val contiguous: Boolean = false)

    abstract val label: String?
    abstract val root: Entry
    abstract fun list(dir: Entry): List<Entry>

    protected abstract val clusterSize: Int
    /** Bytes from the partition's start to cluster 2. */
    protected abstract val heap: Long
    protected abstract fun next(cluster: Long): Long?
    protected abstract val clusters: Long

    private fun valid(c: Long) = c >= 2 && c < clusters + 2

    /** A file's clusters, as runs of (first cluster, how many), kept for the last few files read. */
    private val runsKept = object : LinkedHashMap<Entry, List<LongArray>>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Entry, List<LongArray>>?) = size > 16
    }

    protected fun runs(e: Entry, length: Long?): List<LongArray> = runsKept.getOrPut(e) {
        val out = mutableListOf<LongArray>()
        if (!valid(e.cluster)) return@getOrPut out
        // Never more clusters than the card has, and a chain that comes back on itself ends there: up to 1.0.1 a damaged
        // card's looping chain kept Import reading, and filling memory, until Camera stopped (security check-up OFF-6).
        val wanted = (length?.let { (it + clusterSize - 1) / clusterSize } ?: (MOST_FOLDER / clusterSize)).coerceIn(1, clusters)
        if (e.contiguous && length != null) { out += longArrayOf(e.cluster, minOf(wanted, clusters + 2 - e.cluster)); return@getOrPut out }
        var c = e.cluster
        var seen = 0L
        val visited = HashSet<Long>()
        while (valid(c) && seen < wanted && visited.add(c)) {
            val last = out.lastOrNull()
            if (last != null && last[0] + last[1] == c) last[1]++ else out += longArrayOf(c, 1)
            seen++
            c = next(c) ?: break
        }
        out
    }

    /** Reads up to [len] bytes of [e] from [pos]; how many it read. */
    fun readAt(e: Entry, pos: Long, buf: ByteArray, off: Int, len: Int): Int {
        if (pos >= e.size) return 0
        val want = minOf(len.toLong(), e.size - pos).toInt()
        var done = 0
        var skip = pos
        for (run in runs(e, e.size)) {
            val runBytes = run[1] * clusterSize
            if (skip >= runBytes) { skip -= runBytes; continue }
            val n = minOf(runBytes - skip, (want - done).toLong()).toInt()
            bytes.big(heap + (run[0] - 2) * clusterSize + skip, buf, off + done, n)
            done += n
            skip = 0
            if (done >= want) break
        }
        return done
    }

    /** A folder's bytes: all of its clusters (or [length] of them, for exFAT). */
    protected fun dirBytes(e: Entry, length: Long?): ByteArray {
        // A folder is never read past MOST_FOLDER, whatever size a damaged entry claims.
        val rs = runs(e, minOf(length ?: MOST_FOLDER, MOST_FOLDER))
        val total = rs.sumOf { it[1] } * clusterSize
        val out = ByteArray(minOf(total, MOST_FOLDER).toInt())
        var at = 0
        for (run in rs) {
            val n = minOf(run[1] * clusterSize, (out.size - at).toLong()).toInt()
            if (n <= 0) break
            bytes.big(heap + (run[0] - 2) * clusterSize, out, at, n)
            at += n
        }
        return out
    }

    companion object {
        /** The most of a folder read: 16 MB, far more than a camera's folder of tens of thousands of photos needs. */
        const val MOST_FOLDER = 16L shl 20

        /** The file systems on a card: each partition that holds FAT or exFAT. */
        fun mount(src: BlockSource): List<CardFs> {
            val whole = Bytes(src, 0)
            open(src, 0)?.let { return listOf(it) }  // no partition table ("superfloppy")
            val mbr = whole.small(0, 512)
            if (u16(mbr, 510) != 0xAA55) return emptyList()
            val starts = mutableListOf<Long>()
            for (i in 0 until 4) {
                val e = 446 + i * 16
                val type = mbr[e + 4].toInt() and 0xFF
                val first = u32(mbr, e + 8)
                if (type == 0xEE) starts += gpt(whole, src.blockSize)
                else if (type != 0 && first > 0) starts += first * src.blockSize
            }
            return starts.mapNotNull { runCatching { open(src, it) }.getOrNull() }
        }

        private fun gpt(whole: Bytes, bs: Int): List<Long> {
            val h = whole.small(bs.toLong(), 92)
            if (String(h, 0, 8, Charsets.US_ASCII) != "EFI PART") return emptyList()
            val table = u64(h, 72)
            val count = u32(h, 80).toInt().coerceAtMost(128)
            val size = u32(h, 84).toInt()
            val out = mutableListOf<Long>()
            for (i in 0 until count) {
                val e = whole.small(table * bs + i.toLong() * size, 48)
                if ((0 until 16).all { e[it].toInt() == 0 }) continue
                out += u64(e, 32) * bs
            }
            return out
        }

        private fun open(src: BlockSource, start: Long): CardFs? {
            val b = Bytes(src, start)
            val boot = b.small(0, 512)
            if (String(boot, 3, 8, Charsets.US_ASCII) == "EXFAT   ") return ExFatFs(b, boot)
            if (u16(boot, 510) != 0xAA55) return null
            val perSector = u16(boot, 11)
            val perCluster = boot[13].toInt() and 0xFF
            if (perSector !in setOf(512, 1024, 2048, 4096) || perCluster == 0 || perCluster and (perCluster - 1) != 0) return null
            if ((boot[16].toInt() and 0xFF) == 0) return null
            return FatFs(b, boot)
        }

        /** A FAT date and time (local time on the camera's clock), in milliseconds. */
        internal fun dosTime(date: Int, time: Int, extraMs: Int = 0, zone: ZoneId? = null): Long = runCatching {
            val t = LocalDateTime.of(1980 + (date shr 9), (date shr 5) and 15, date and 31,
                time shr 11, (time shr 5) and 63, ((time and 31) * 2).coerceAtMost(59))
            t.atZone(zone ?: ZoneId.systemDefault()).toInstant().toEpochMilli() + extraMs
        }.getOrDefault(0L)
    }
}

/** FAT32 and FAT16. */
class FatFs(bytes: Bytes, boot: ByteArray) : CardFs(bytes) {
    private val perSector = u16(boot, 11)
    override val clusterSize = perSector * (boot[13].toInt() and 0xFF)
    private val reserved = u16(boot, 14)
    private val fats = boot[16].toInt() and 0xFF
    private val rootEntries = u16(boot, 17)
    private val fatSectors = u16(boot, 22).toLong().takeIf { it != 0L } ?: u32(boot, 36)
    private val totalSectors = u16(boot, 19).toLong().takeIf { it != 0L } ?: u32(boot, 32)
    private val rootSectors = (rootEntries * 32L + perSector - 1) / perSector
    private val fatAt = reserved.toLong() * perSector
    private val rootAt = (reserved + fats * fatSectors) * perSector
    override val heap = rootAt + rootSectors * perSector
    override val clusters = (totalSectors * perSector - heap) / clusterSize
    private val fat32 = clusters >= 65525

    override val label: String? = String(boot, if (fat32) 71 else 43, 11, Charsets.US_ASCII).trim().takeIf { it.isNotEmpty() && it != "NO NAME" }
    override val root = Entry("", true, 0, 0, if (fat32) u32(boot, 44) else 0)

    override fun next(cluster: Long): Long? = if (fat32) {
        val v = u32(bytes.small(fatAt + cluster * 4, 4), 0) and 0x0FFFFFFF
        v.takeIf { it in 2 until 0x0FFFFFF7 }
    } else {
        val v = u16(bytes.small(fatAt + cluster * 2, 2), 0).toLong()
        v.takeIf { it in 2 until 0xFFF7 }
    }

    override fun list(dir: Entry): List<Entry> {
        val raw = if (dir.cluster == 0L && !fat32) bytes.small(rootAt, (rootSectors * perSector).toInt()) else dirBytes(dir, null)
        val out = mutableListOf<Entry>()
        val long = arrayOfNulls<String>(20)
        var longCount = 0
        var i = 0
        while (i + 32 <= raw.size) {
            val at = i
            i += 32
            val first = raw[at].toInt() and 0xFF
            if (first == 0) break
            if (first == 0xE5) { longCount = 0; continue }
            val attr = raw[at + 11].toInt() and 0xFF
            if (attr == 0x0F) {
                val seq = first and 0x1F
                if (first and 0x40 != 0) { long.fill(null); longCount = seq }
                if (seq in 1..20) long[seq - 1] = longPart(raw, at)
                continue
            }
            if (attr and 0x08 != 0) { longCount = 0; continue }
            val short = shortName(raw, at)
            val name = if (longCount > 0 && (0 until longCount).all { long[it] != null }) (0 until longCount).joinToString("") { long[it]!! } else short
            longCount = 0
            if (name == "." || name == "..") continue
            val cluster = (u16(raw, at + 20).toLong() shl 16) or u16(raw, at + 26).toLong()
            out += Entry(name, attr and 0x10 != 0, u32(raw, at + 28), dosTime(u16(raw, at + 24), u16(raw, at + 22)), cluster)
        }
        return out
    }

    private fun longPart(raw: ByteArray, at: Int): String {
        val sb = StringBuilder()
        for (o in intArrayOf(1, 3, 5, 7, 9, 14, 16, 18, 20, 22, 24, 28, 30)) {
            val c = u16(raw, at + o)
            if (c == 0 || c == 0xFFFF) break
            sb.append(c.toChar())
        }
        return sb.toString()
    }

    private fun shortName(raw: ByteArray, at: Int): String {
        val case = raw[at + 12].toInt()
        val chars = ByteArray(11) { raw[at + it] }
        if ((chars[0].toInt() and 0xFF) == 0x05) chars[0] = 0xE5.toByte()
        var base = String(chars, 0, 8, Charsets.ISO_8859_1).trimEnd()
        var ext = String(chars, 8, 3, Charsets.ISO_8859_1).trimEnd()
        if (case and 0x08 != 0) base = base.lowercase()
        if (case and 0x10 != 0) ext = ext.lowercase()
        return if (ext.isEmpty()) base else "$base.$ext"
    }
}

/** exFAT: SDXC cards, 64 GB and up. */
class ExFatFs(bytes: Bytes, boot: ByteArray) : CardFs(bytes) {
    private val sector = 1 shl (boot[108].toInt() and 0xFF)
    override val clusterSize = sector shl (boot[109].toInt() and 0xFF)
    private val fatAt = u32(boot, 80) * sector
    override val heap = u32(boot, 88) * sector
    override val clusters = u32(boot, 92)
    override val root = Entry("", true, 0, 0, u32(boot, 96))
    override var label: String? = null
        private set

    init { runCatching { list(root) } }

    override fun next(cluster: Long): Long? {
        val v = u32(bytes.small(fatAt + cluster * 4, 4), 0)
        return v.takeIf { it in 2 until 0xFFFFFFF7 }
    }

    override fun list(dir: Entry): List<Entry> {
        val raw = dirBytes(dir, if (dir === root || dir.cluster == root.cluster) null else dir.size)
        val out = mutableListOf<Entry>()
        var i = 0
        while (i + 32 <= raw.size) {
            val at = i
            val type = raw[at].toInt() and 0xFF
            if (type == 0) break
            i += 32
            when (type) {
                0x83 -> {  // the card's name
                    val n = (raw[at + 1].toInt() and 0xFF).coerceAtMost(11)
                    label = String(CharArray(n) { u16(raw, at + 2 + it * 2).toChar() }).takeIf { it.isNotBlank() }
                }
                0x85 -> {  // a file: then its stream and name entries
                    val more = raw[at + 1].toInt() and 0xFF
                    if (more < 2 || at + 32 * (more + 1) > raw.size) continue
                    val attrs = u16(raw, at + 4)
                    val stamp = u32(raw, at + 12)
                    val tenMs = raw[at + 21].toInt() and 0xFF
                    val utc = raw[at + 24].toInt() and 0xFF
                    val s = at + 32
                    if ((raw[s].toInt() and 0xFF) != 0xC0) { i = at + 32 * (more + 1); continue }
                    val flags = raw[s + 1].toInt() and 0xFF
                    val nameLength = raw[s + 3].toInt() and 0xFF
                    val cluster = u32(raw, s + 20)
                    val size = u64(raw, s + 24)
                    val name = StringBuilder()
                    for (k in 2..more) {
                        val n = at + 32 * k
                        if ((raw[n].toInt() and 0xFF) != 0xC1) break
                        for (c in 0 until 15) if (name.length < nameLength) name.append(u16(raw, n + 2 + c * 2).toChar())
                    }
                    i = at + 32 * (more + 1)
                    val zone = if (utc and 0x80 != 0) ZoneOffset.ofTotalSeconds(((utc shl 25) shr 25) * 15 * 60) else null
                    val time = dosTime((stamp shr 16).toInt(), (stamp and 0xFFFF).toInt(), tenMs * 10, zone)
                    out += Entry(name.toString(), attrs and 0x10 != 0, size, time, cluster, contiguous = flags and 2 != 0)
                }
            }
        }
        return out
    }
}
