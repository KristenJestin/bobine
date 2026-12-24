package org.bobine.app

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The last pages take the app's own shapes (#309); the emulator's tests see the rest. */
class SameShapesTest {
    @Test
    fun every_question_of_the_app_looks_the_same() {
        val sources = File("src/main/java/org/bobine/app").listFiles { file -> file.extension == "kt" }.orEmpty().toList()
        assertTrue("no source read from ${File(".").absolutePath}", sources.isNotEmpty())
        // One shared dialog: no page draws a question of its own.
        val own = sources.filter { it.name != "Question.kt" && it.readText().contains("AlertDialog(") }.map { it.name }.sorted()
        assertEquals("these draw a question of their own", emptyList<String>(), own)
    }

    @Test
    fun the_licences_read_as_a_text() {
        val markdown = File("../../../THIRD-PARTY-NOTICES.md").readText()
        val blocks = notices(markdown)

        // Headings.
        assertEquals(listOf("Third-party notices"), blocks.filter { it.kind == NoticeKind.Title }.map { it.text })
        assertEquals(
            listOf("Phosphor icons", "libmpv for Android (the Android app)", "The Android app's other libraries", "The Android app's Rust core"),
            blocks.filter { it.kind == NoticeKind.Heading }.map { it.text },
        )
        // No Markdown left, and paragraphs that wrap by themselves: no line cut in a block.
        blocks.forEach { block ->
            assertFalse("a block keeps a line break: ${block.text.take(80)}", block.text.contains('\n'))
            assertFalse("a block keeps Markdown: ${block.text.take(80)}", block.text.startsWith("#") || "](" in block.text || "```" in block.text || "|" in block.text)
        }
        assertTrue("the licences' texts are not set apart", blocks.count { it.kind == NoticeKind.Licence } >= 3)
        assertTrue("the libraries are not items", blocks.count { it.kind == NoticeKind.Item } >= 15)
        // Links that open, on their words.
        val links = blocks.flatMap { block -> block.links.map { block.text.substring(it.start, it.end) to it.url } }
        assertTrue("Phosphor's link is lost: $links", "Phosphor Icons" to "https://phosphoricons.com" in links)
        assertTrue("mpv's link is lost: $links", "mpv" to "https://mpv.io" in links)
        assertTrue(
            "a bare address is not a link: $links",
            "https://github.com/mozilla/uniffi-rs/tree/v0.32.2" to "https://github.com/mozilla/uniffi-rs/tree/v0.32.2" in links,
        )
        // None left out: every word of the file is said, in its order, but the links' addresses
        // (behind their words) and the table's header.
        val said = markdown.replace(Regex("""\]\([^)]*\)"""), "]").lines().filterNot { it.startsWith("| Component") }.joinToString("\n")
        assertEquals(words(said), words(blocks.joinToString("\n") { it.text }))
    }

    private fun words(text: String) = text.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
}
