package app.luna.player

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** Keeps SPACING.md true: gaps, padding and corners come from Space and Corner, never from a loose number. */
class SpacingTest {
    // shortcut: being rebuilt on the dj-mix branch. Take each off once it follows SPACING.md.
    private val notYet = setOf("MixEditor.kt", "PlaylistMix.kt")
    private val spacing = Regex("""\b(padding|PaddingValues|spacedBy|RoundedCornerShape|Spacer)\(""")
    private val loose = Regex("""(?<![\w.])[1-9]\d*(\.\d+)?\.dp""")

    @Test
    fun `no loose numbers in gaps, padding or corners`() {
        val found = File("src/main/java").walk().filter { it.extension == "kt" && it.name !in notYet }.flatMap { file ->
            val lines = file.readLines()
            val text = lines.joinToString("\n")
            spacing.findAll(text).filter { loose.containsMatchIn(inside(text, it.range.last)) }.mapNotNull {
                val line = text.substring(0, it.range.first).count { c -> c == '\n' }
                val excused = "off grid:" in lines[line] || "off grid:" in lines.getOrElse(line - 1) { "" }
                if (excused) null else "${file.name}:${line + 1} ${lines[line].trim().take(100)}"
            }
        }.toList()
        assertEquals("Use Space or Corner, or say why not in a comment with \"off grid:\"\n" + found.joinToString("\n"), 0, found.size)
    }

    /** What is between the bracket at [open] and the one that closes it. */
    private fun inside(text: String, open: Int): String {
        var depth = 0
        for (i in open until text.length) {
            if (text[i] == '(') depth++
            if (text[i] == ')' && --depth == 0) return text.substring(open, i)
        }
        return text.substring(open)
    }
}
