package app.rebanho.protocol

/**
 * Finds the URL under a tapped cell in plain terminal text. A logical line is given as its screen
 * rows, each exactly `columns` chars wide, so a URL that wrapped onto the next row is still whole.
 */
object LinkFinder {
    private val URL = Regex("""(?:https?|ftp|file)://[^\s<>"'`│┃|]+|www\.[^\s<>"'`│┃|]+""")
    private const val TRAILING = ".,;:!?'\")]}>*"

    /** The URL covering [column] of row [rowIndex] of [rows], or null. */
    fun at(rows: List<String>, rowIndex: Int, column: Int): String? {
        if (rowIndex !in rows.indices) return null
        val width = rows.maxOf { it.length }
        val text = rows.joinToString("") { it.padEnd(width) }
        val offset = rowIndex * width + column
        for (m in URL.findAll(text)) {
            val url = trim(m.value)
            if (offset >= m.range.first && offset < m.range.first + url.length) {
                return if (url.startsWith("www.")) "https://$url" else url
            }
        }
        return null
    }

    /** A path to an image file: absolute, from home (~/), or relative to the terminal's folder. */
    private val IMAGE_PATH = Regex(
        """(?<![\w/~.-])(?:~/|/|\.\.?/)?(?:[\w.@%+-]+/)*[\w@%+-][\w.@%+-]*\.(?:png|jpe?g|gif|webp|heic|heif|bmp)(?!\w|\.\w)""",
        RegexOption.IGNORE_CASE,
    )

    private val IMAGE_EXT = Regex("""\.(?:png|jpe?g|gif|webp|heic|heif|bmp)$""", RegexOption.IGNORE_CASE)

    /** Whether a path (say, of a file:// link) names an image the app can show. */
    fun isImagePath(path: String) = IMAGE_EXT.containsMatchIn(path)

    /** The image path covering [column] of row [rowIndex] of [rows], or null. */
    fun imagePathAt(rows: List<String>, rowIndex: Int, column: Int): String? {
        if (rowIndex !in rows.indices) return null
        val width = rows.maxOf { it.length }
        val text = rows.joinToString("") { it.padEnd(width) }
        val offset = rowIndex * width + column
        return IMAGE_PATH.findAll(text).firstOrNull { offset in it.range }?.value
    }

    /** Drops punctuation that ends a sentence, keeping a ")" that closes a "(" inside the URL. */
    private fun trim(raw: String): String {
        var url = raw
        while (url.isNotEmpty() && url.last() in TRAILING) {
            if (url.last() == ')' && url.count { it == '(' } >= url.count { it == ')' }) break
            url = url.dropLast(1)
        }
        return url
    }
}
