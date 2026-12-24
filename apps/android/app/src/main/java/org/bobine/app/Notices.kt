package org.bobine.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** What a block of the licences is (#309). */
enum class NoticeKind { Title, Heading, Paragraph, Item, Licence }

/** A link of a block: its words, from [start] to [end] in the block's text, open [url]. */
data class NoticeLink(val start: Int, val end: Int, val url: String)

/** A block of the licences, its text on one line, wrapped by the screen. */
data class NoticeBlock(val kind: NoticeKind, val text: String, val links: List<NoticeLink> = emptyList())

/**
 * The blocks of `THIRD-PARTY-NOTICES.md`, read as a text (#309): its headings, its paragraphs and
 * its items with their cut lines joined, a table's rows as items (`mpv, 0.41.0: GPL-2.0-or-later`,
 * its header left out), a licence quoted between fences as its paragraphs, word for word. Links
 * keep their words, and so do inline code and bold, without their marks.
 */
internal fun notices(markdown: String): List<NoticeBlock> {
    val blocks = mutableListOf<NoticeBlock>()
    val words = StringBuilder()
    var kind = NoticeKind.Paragraph
    var fenced = false
    var table = false
    fun flush() {
        if (words.isNotBlank()) {
            val text = words.toString().trim()
            blocks += if (kind == NoticeKind.Licence) NoticeBlock(kind, text) else inline(kind, text)
        }
        words.clear()
    }
    fun add(line: String, of: NoticeKind) {
        if (words.isEmpty()) kind = of else words.append(' ')
        words.append(line.trim())
    }
    for (line in markdown.lines()) {
        val opensTable = line.startsWith("|") && !table
        if (!line.startsWith("|")) table = false
        when {
            line.trimStart().startsWith("```") -> {
                flush()
                fenced = !fenced
            }
            fenced -> if (line.isBlank()) flush() else add(line, NoticeKind.Licence)
            line.isBlank() -> flush()
            line.startsWith("#") -> {
                flush()
                val level = line.takeWhile { it == '#' }.length
                add(line.drop(level), if (level == 1) NoticeKind.Title else NoticeKind.Heading)
                flush()
            }
            // A table's first row is its header, the next its rule.
            opensTable -> {
                flush()
                table = true
            }
            line.startsWith("|") -> {
                val cells = line.trim().trim('|').split('|').map { it.trim() }
                if (cells.any { cell -> cell.any { it != '-' && it != ':' } }) {
                    add(cells.dropLast(1).joinToString(", ") + ": " + cells.last(), NoticeKind.Item)
                    flush()
                }
            }
            line.startsWith("- ") -> {
                flush()
                add(line.drop(2), NoticeKind.Item)
            }
            else -> add(line, NoticeKind.Paragraph)
        }
    }
    flush()
    return blocks
}

/** A link `[words](address)`, inline code, bold, or a bare address, its last stop left out. */
private val INLINE = Regex("""\[([^\]]+)]\(([^)\s]+)\)|`([^`]+)`|\*\*([^*]+)\*\*|(https?://[^\s)]*[^\s).,:;])""")

private fun inline(kind: NoticeKind, raw: String): NoticeBlock {
    val text = StringBuilder()
    val links = mutableListOf<NoticeLink>()
    var at = 0
    for (found in INLINE.findAll(raw)) {
        text.append(raw, at, found.range.first)
        val (linked, address, code, bold, bare) = found.destructured
        when {
            linked.isNotEmpty() -> {
                val words = linked.replace("`", "")
                links += NoticeLink(text.length, text.length + words.length, address)
                text.append(words)
            }
            code.isNotEmpty() -> text.append(code)
            bold.isNotEmpty() -> text.append(bold)
            else -> {
                links += NoticeLink(text.length, text.length + bare.length, bare)
                text.append(bare)
            }
        }
        at = found.range.last + 1
    }
    text.append(raw, at, raw.length)
    return NoticeBlock(kind, text.toString(), links)
}

/** A block of the licences as the page shows it; a press on a link opens it. */
@Composable
internal fun Notice(block: NoticeBlock) {
    val linked = buildAnnotatedString {
        append(block.text)
        block.links.forEach { link ->
            addLink(LinkAnnotation.Url(link.url, TextLinkStyles(SpanStyle(color = Cream, textDecoration = TextDecoration.Underline))), link.start, link.end)
        }
    }
    when (block.kind) {
        NoticeKind.Title -> Text(linked, color = Cream, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, lineHeight = 26.sp)
        NoticeKind.Heading -> Text(linked, color = Cream, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, lineHeight = 22.sp, modifier = Modifier.padding(top = 12.dp))
        NoticeKind.Paragraph -> Text(linked, color = Cream.copy(alpha = 0.85f), fontSize = 14.sp, lineHeight = 21.sp)
        NoticeKind.Item -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("•", color = Muted, fontSize = 14.sp, lineHeight = 21.sp)
            Text(linked, color = Cream.copy(alpha = 0.85f), fontSize = 14.sp, lineHeight = 21.sp)
        }
        NoticeKind.Licence -> Text(linked, color = Muted, fontSize = 13.sp, lineHeight = 19.sp)
    }
}
