package org.bobine.app

/** What a block of the licences is (#309). */
enum class NoticeKind { Title, Heading, Paragraph, Item, Licence }

/** A link of a block: its words, from [start] to [end] in the block's text, open [url]. */
data class NoticeLink(val start: Int, val end: Int, val url: String)

/** A block of the licences, its text on one line, wrapped by the screen. */
data class NoticeBlock(val kind: NoticeKind, val text: String, val links: List<NoticeLink> = emptyList())

/** The blocks of `THIRD-PARTY-NOTICES.md`, read as a text. */
internal fun notices(markdown: String): List<NoticeBlock> = listOf(NoticeBlock(NoticeKind.Paragraph, markdown))
