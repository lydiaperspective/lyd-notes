package com.lyd.notes

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import java.util.UUID

private val drawingInfo = Regex("^lyd-drawing ([a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12})$")
internal fun drawingFenceId(info: String): String? = drawingInfo.matchEntire(info)?.groupValues?.get(1)
internal fun drawingMarkdown(id: String, data: String): String = "```lyd-drawing $id\n$data\n```"
internal fun DocumentBlock.Drawing.data(text: String) = text.substring(contentStart, contentEnd)
internal fun drawingBlocks(text: String): List<DocumentBlock.Drawing> =
    if ("lyd-drawing " in text) documentBlocks(text).filterIsInstance<DocumentBlock.Drawing>() else emptyList()

/** Insert without deleting selected prose, and outside a complete fenced block/table. */
internal fun insertDrawing(body: TextFieldValue, data: String, id: String = UUID.randomUUID().toString()): TextFieldValue? {
    if (readCanvas(data) == null || drawingFenceId("lyd-drawing $id") == null || drawingBlocks(body.text).any { it.id == id }) return null
    val cursor = body.selection.max
    // Insert after the current line (or entire non-prose block). Existing Markdown
    // markers and selected text must not be split by a drawing.
    val block = documentBlocks(body.text).firstOrNull { it !is DocumentBlock.Prose && cursor in it.start..it.end }
    val position = block?.end ?: body.text.indexOf('\n', cursor).let { if (it < 0) body.text.length else it }
    val prefix = if (position > 0 && body.text[position - 1] != '\n') "\n\n" else ""
    val suffix = if (body.text.getOrNull(position) == '\n') "\n" else "\n\n"
    val fragment = prefix + drawingMarkdown(id, data) + suffix
    val updated = body.text.replaceRange(position, position, fragment)
    if (updated.length > 250_000 || drawingBlocks(updated).none { it.id == id }) return null
    return TextFieldValue(updated, TextRange(position + fragment.length))
}

/** Require the same drawing contents and a unique ID, not stale offsets. */
internal fun replaceDrawing(body: TextFieldValue, id: String, expected: String, data: String): TextFieldValue? {
    if (readCanvas(data) == null) return null
    val block = drawingBlocks(body.text).singleOrNull { it.id == id } ?: return null
    if (block.data(body.text) != expected) return null
    val updated = body.text.replaceRange(block.contentStart, block.contentEnd, data)
    if (updated.length > 250_000) return null
    return TextFieldValue(updated, remapSelection(body.text, updated, body.selection))
}

internal fun removeDrawing(body: TextFieldValue, id: String, expected: String): TextFieldValue? {
    val block = drawingBlocks(body.text).singleOrNull { it.id == id } ?: return null
    if (block.data(body.text) != expected) return null
    val updated = body.text.removeRange(block.start, block.end)
    return TextFieldValue(updated, remapSelection(body.text, updated, body.selection))
}

internal fun drawingSummary(text: String): String {
    var value = text
    for (block in drawingBlocks(text).asReversed()) value = value.replaceRange(block.start, block.end, "[Drawing]")
    return value
}

/** Drawings are atomic on live merge, even when two JSON edits touch different characters. */
internal fun drawingMergeConflict(base: String, remote: String, local: String): Boolean {
    if ("lyd-drawing " !in base) return false
    fun values(text: String) = drawingBlocks(text).groupBy { it.id }.mapValues { (_, blocks) -> blocks.map { it.data(text) } }
    val b = values(base); val r = values(remote); val l = values(local)
    return b.keys.any { r[it] != b[it] && l[it] != b[it] && r[it] != l[it] }
}

internal data class DrawingSession(
    val id: String,
    val base: TextFieldValue,
    val original: String?,
    val draft: String,
    val initial: String = draft
)
