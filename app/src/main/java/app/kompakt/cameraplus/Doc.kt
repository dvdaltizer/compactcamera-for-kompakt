package app.kompakt.cameraplus

/**
 * The documents that ship inside the app (the privacy policy, the terms and the open-source licences), cut into
 * blocks to show a page at a time. Written for the two kinds of text they come in: short Markdown (# titles,
 * ## sections, - bullets, **bold**, *a note in italics*) and plain licence text, whose hard-wrapped lines are joined
 * back into paragraphs so they fill the Kompakt's narrow screen.
 */
object Doc {
    sealed class Block {
        abstract val text: String
        data class Heading(override val text: String) : Block()
        data class Para(override val text: String) : Block()
        data class Bullet(override val text: String) : Block()
        /** A line in italics, such as who made it and when it took effect. */
        data class Note(override val text: String) : Block()
    }

    fun parse(source: String): List<Block> {
        val out = mutableListOf<Block>()
        val lines = mutableListOf<String>()
        var bullet = false
        fun flush() {
            if (lines.isEmpty()) return
            val text = lines.joinToString(" ") { it.trim() }.replace(Regex("\\s+"), " ").trim()
            lines.clear()
            if (text.isEmpty()) return
            out += when {
                bullet -> Block.Bullet(text)
                text.length > 2 && text.startsWith("*") && !text.startsWith("**") && text.endsWith("*") -> Block.Note(text.trim('*').trim())
                else -> Block.Para(text)
            }
            bullet = false
        }
        for (raw in source.lines()) {
            val line = raw.trimEnd()
            val t = line.trim()
            when {
                t.isEmpty() -> flush()
                // The document's own title: the screen's header says it.
                t.startsWith("# ") -> flush()
                t.startsWith("## ") -> { flush(); out += Block.Heading(t.removePrefix("## ").trim()) }
                // Licence sections, "==== Apache License 2.0 ====".
                t.startsWith("====") && t.endsWith("====") -> { flush(); out += Block.Heading(t.trim('=').trim()) }
                t.startsWith("- ") -> { flush(); bullet = true; lines += t.removePrefix("- ") }
                else -> lines += t
            }
        }
        flush()
        return out
    }

    /** [text] in pieces, each bold or not, from Markdown's **bold**. */
    fun spans(text: String): List<Pair<String, Boolean>> {
        val parts = text.split("**")
        // An odd count of ** leaves the last one as written.
        if (parts.size % 2 == 0) return listOf(text to false)
        return parts.mapIndexedNotNull { i, s -> if (s.isEmpty()) null else s to (i % 2 == 1) }
    }
}
