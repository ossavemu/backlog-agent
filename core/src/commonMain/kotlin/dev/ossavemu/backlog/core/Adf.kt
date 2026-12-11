package dev.ossavemu.backlog.core

import kotlinx.serialization.Serializable

/**
 * A node of Atlassian Document Format, the JSON tree Jira Cloud uses for rich text such as issue
 * descriptions. Only the attributes needed to render plain text are modelled; unknown ones are
 * ignored by the JSON reader.
 */
@Serializable
data class AdfNode(
    val type: String,
    val text: String? = null,
    val content: List<AdfNode> = emptyList(),
    val attrs: AdfAttrs? = null,
)

@Serializable
data class AdfAttrs(
    /** mention, emoji, status. */
    val text: String? = null,
    /** emoji fallback, e.g. ":tada:". */
    val shortName: String? = null,
    /** inlineCard, blockCard, embedCard. */
    val url: String? = null,
    /** orderedList's first number. */
    val order: Int? = null,
    /** taskItem: "TODO" or "DONE". */
    val state: String? = null,
    /** media: the file name of an embedded image. */
    val alt: String? = null,
)

/** Readable plain text: paragraphs apart, lists with bullets or numbers, tables as "a | b". */
fun AdfNode.toPlainText(): String = blocks(content).trim()

private fun blocks(nodes: List<AdfNode>, indent: String = ""): String =
    nodes.map { block(it, indent) }.filter { it.isNotBlank() }.joinToString("\n\n")

private fun block(n: AdfNode, indent: String): String = when (n.type) {
    "paragraph", "heading", "codeBlock" -> indent + inline(n.content).replace("\n", "\n$indent")
    "bulletList" -> n.content.joinToString("\n") { item(it, indent, "• ") }
    "orderedList" -> {
        val first = n.attrs?.order ?: 1
        n.content.mapIndexed { i, it -> item(it, indent, "${first + i}. ") }.joinToString("\n")
    }
    "taskList" -> n.content.joinToString("\n") { item(it, indent, if (it.attrs?.state == "DONE") "[x] " else "[ ] ") }
    "blockquote" -> blocks(n.content, "$indent> ")
    "rule" -> "$indent---"
    "table" -> n.content.joinToString("\n") { row ->
        indent + row.content.joinToString(" | ") { cell -> blocks(cell.content).replace("\n\n", " ").replace("\n", " ") }
    }
    // Images live in the task's attachments; the text keeps a marker where each one sat.
    "mediaSingle", "mediaGroup" -> n.content.mapNotNull { m -> m.attrs?.alt?.let { "$indent[imagen: $it]" } }.joinToString("\n")
    "media", "mediaInline" -> n.attrs?.alt?.let { "$indent[imagen: $it]" }.orEmpty()
    "blockCard", "embedCard" -> indent + n.attrs?.url.orEmpty()
    else -> if (n.content.any { it.type == "text" }) indent + inline(n.content) else blocks(n.content, indent)
}

/** A list item: its marker on the first line, nested lists indented under it. */
private fun item(n: AdfNode, indent: String, marker: String): String {
    val inner = n.content
    if (inner.isEmpty() || inner.all { it.type == "text" || it.type == "hardBreak" || it.type == "mention" }) {
        return indent + marker + inline(inner)
    }
    val first = inner.first()
    val head = if (first.type == "paragraph") indent + marker + inline(first.content) else indent + marker.trimEnd()
    val rest = (if (first.type == "paragraph") inner.drop(1) else inner)
        .map { block(it, "$indent  ") }.filter { it.isNotBlank() }
    return (listOf(head) + rest).joinToString("\n")
}

private fun inline(nodes: List<AdfNode>): String = buildString {
    for (n in nodes) {
        when (n.type) {
            "text" -> append(n.text.orEmpty())
            "hardBreak" -> append('\n')
            "mention", "status" -> append(n.attrs?.text.orEmpty())
            "emoji" -> append(n.attrs?.text ?: n.attrs?.shortName.orEmpty())
            "inlineCard" -> append(n.attrs?.url.orEmpty())
            else -> append(inline(n.content))
        }
    }
}
