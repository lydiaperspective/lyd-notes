package com.lyd.notes

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue

/** Source ranges, not a second document model. The Markdown string remains the sync format. */
internal sealed interface DocumentBlock {
    val start: Int
    val end: Int
    data class Prose(override val start: Int, override val end: Int) : DocumentBlock
    data class Photo(override val start: Int, override val end: Int, val id: String, val alt: String) : DocumentBlock
    data class Drawing(override val start: Int, override val end: Int,
        val id: String, val contentStart: Int, val contentEnd: Int) : DocumentBlock
    data class Table(val data: TableData) : DocumentBlock {
        override val start get() = data.start
        override val end get() = data.end
    }
    data class Code(
        override val start: Int, override val end: Int,
        val contentStart: Int, val contentEnd: Int,
        val openerEnd: Int, val closerStart: Int,
        val marker: String, val language: String
    ) : DocumentBlock
}

private val attachedPhoto = Regex("(?<!\\\\)!\\[([^]\\r\\n]*)]\\((?:/api/photos/|photos/)([a-f0-9-]{36})(?:\\.jpg)?\\)")

private val openingFence = Regex("^ {0,3}(`{3,}|~{3,})(.*)$")

/** Preserve all offsets and whitespace, including adjacent and empty blocks. Only complete
 * top-level fences are split out; incomplete/nested Markdown remains editable as prose. */
internal fun documentBlocks(text: String): List<DocumentBlock> {
    val blocks = mutableListOf<DocumentBlock>()
    var proseStart = 0
    var offset = 0
    while (offset < text.length) {
        val lineEnd = text.indexOf('\n', offset).let { if (it < 0) text.length else it }
        val line = text.substring(offset, lineEnd).removeSuffix("\r")
        val match = openingFence.matchEntire(line)
        val marker = match?.groupValues?.get(1)
        val info = match?.groupValues?.get(2).orEmpty().trim()
        if (marker != null && (marker[0] != '`' || '`' !in info) && lineEnd < text.length) {
            val contentStart = lineEnd + 1
            var closeStart = contentStart
            var found = false
            val closePattern = Regex("^ {0,3}" + Regex.escape(marker[0].toString()) + "{${marker.length},}[ \t]*$")
            while (closeStart < text.length) {
                val closeEnd = text.indexOf('\n', closeStart).let { if (it < 0) text.length else it }
                if (closePattern.matches(text.substring(closeStart, closeEnd).removeSuffix("\r"))) {
                    val contentEnd = if (closeStart == contentStart) contentStart else
                        (closeStart - 1 - if (text.getOrNull(closeStart - 2) == '\r') 1 else 0)
                    blocks += DocumentBlock.Prose(proseStart, offset)
                    val drawingId = drawingFenceId(info)
                    blocks += if (drawingId != null) DocumentBlock.Drawing(offset, closeEnd, drawingId, contentStart, contentEnd)
                        else DocumentBlock.Code(offset, closeEnd, contentStart, contentEnd, lineEnd, closeStart, marker, info)
                    proseStart = closeEnd
                    offset = closeEnd + 1
                    found = true
                    break
                }
                closeStart = closeEnd + 1
            }
            // No closing fence: CommonMark treats the rest as code, but keep it in the source
            // editor so the user can finish the fence. Do not misidentify a nested opener.
            if (found) continue else break
        }
        // Recognize tables and app-owned photo references only outside fenced code.
        val table = markdownTableAt(text,offset)
        if (table != null) {
            blocks += DocumentBlock.Prose(proseStart,offset)
            blocks += DocumentBlock.Table(table)
            proseStart = table.end
            offset = table.end+1
            continue
        }
        if ("![" in line && !line.startsWith("    ") && !line.startsWith("\t")) {
            val code = inlinePairs(line).filter { it.opening == "`" }
            for (matchPhoto in attachedPhoto.findAll(line)) {
                if (code.any { matchPhoto.range.first in it.start until it.end }) continue
                val start = offset+matchPhoto.range.first
                val end = offset+matchPhoto.range.last+1
                blocks += DocumentBlock.Prose(proseStart,start)
                blocks += DocumentBlock.Photo(start,end,matchPhoto.groupValues[2],matchPhoto.groupValues[1])
                proseStart = end
            }
        }
        offset = lineEnd + 1
    }
    blocks += DocumentBlock.Prose(proseStart, text.length)
    return blocks
}

internal fun blockAt(blocks: List<DocumentBlock>, cursor: Int): Int {
    val code = blocks.indexOfFirst { it is DocumentBlock.Code && cursor in it.contentStart..it.contentEnd }
    if (code >= 0) return code
    val prose = blocks.indexOfFirst { it is DocumentBlock.Prose && cursor in it.start..it.end }
    if (prose >= 0) return prose
    // Photos and tables have their own controls and must not receive prose focus.
    return blocks.indexOfFirst { it is DocumentBlock.Prose && it.start >= cursor }
        .takeIf { it >= 0 } ?: blocks.indexOfLast { it is DocumentBlock.Prose }.coerceAtLeast(0)
}

internal fun insertCodeBlock(body: TextFieldValue): TextFieldValue {
    val start = body.selection.min
    val end = body.selection.max
    val selected = body.text.substring(start, end)
    val marker = safeFence("```", selected)
    val prefix = if (start > 0 && body.text[start - 1] != '\n') "\n\n" else ""
    val suffix = if (end < body.text.length && body.text[end] != '\n') "\n\n" else "\n"
    val contentStart = start + prefix.length + marker.length + 1
    val replacement = "$prefix$marker\n$selected\n$marker$suffix"
    return TextFieldValue(body.text.replaceRange(start, end, replacement), TextRange(contentStart, contentStart + selected.length))
}

private fun safeFence(marker: String, code: String): String {
    val longest = Regex(Regex.escape(marker[0].toString()) + "+").findAll(code).maxOfOrNull { it.value.length } ?: 0
    return marker[0].toString().repeat(maxOf(marker.length, longest + 1))
}

/** Edit raw code without invoking Markdown shortcuts. Enlarge the fence when pasted code
 * contains a possible closing marker, so the pasted text stays inside the same block. */
internal fun replaceCode(body: TextFieldValue, block: DocumentBlock.Code, value: TextFieldValue): TextFieldValue {
    val marker = safeFence(block.marker, value.text)
    val oldHeader = body.text.substring(block.start, block.contentStart)
    val header = oldHeader.replaceFirst(block.marker, marker)
    val closer = body.text.substring(block.closerStart, block.end)
    val closing = if (marker.length > block.marker.length) closer.replaceFirst(Regex(Regex.escape(marker[0].toString()) + "{3,}"), marker) else closer
    val newline = if (oldHeader.endsWith("\r\n")) "\r\n" else "\n"
    val replacement = header + value.text + newline + closing
    val base = block.start + header.length
    return TextFieldValue(body.text.replaceRange(block.start, block.end, replacement),
        TextRange(base + value.selection.start, base + value.selection.end),
        value.composition?.let { TextRange(base + it.start, base + it.end) })
}

internal fun setCodeLanguage(body: TextFieldValue, block: DocumentBlock.Code, language: String): TextFieldValue {
    val safe = language.trim().replace(Regex("[^A-Za-z0-9_+.#-]"), "").take(40)
    val line = body.text.substring(block.start, block.openerEnd)
    val prefix = line.substringBefore(block.marker)
    val header = prefix + block.marker + safe + if (line.endsWith("\r")) "\r" else ""
    val updated = body.text.replaceRange(block.start, block.openerEnd, header)
    val delta = header.length - line.length
    fun adjusted(offset: Int) = if (offset in block.contentStart..block.contentEnd) offset + delta else block.contentStart + delta
    return TextFieldValue(updated, TextRange(adjusted(body.selection.start), adjusted(body.selection.end)))
}

internal fun exitCodeBlock(body: TextFieldValue, block: DocumentBlock.Code): TextFieldValue {
    val following = body.text.substring(block.end)
    val insert = when {
        following.startsWith("\n\n") -> ""
        following.startsWith("\n") -> "\n"
        else -> "\n\n"
    }
    return TextFieldValue(body.text.replaceRange(block.end, block.end, insert), TextRange(block.end + 2))
}

/** Indent at the caret, or indent selected lines without deleting the selected code. */
internal fun indentCode(value: TextFieldValue, spaces: Int): TextFieldValue {
    val indent = " ".repeat(spaces.coerceIn(1, 8))
    val start = value.selection.min
    val end = value.selection.max
    if (start == end) return TextFieldValue(value.text.replaceRange(start, end, indent), TextRange(start + indent.length))
    val positions = mutableListOf(value.text.lastIndexOf('\n', start - 1) + 1)
    var next = value.text.indexOf('\n', start)
    while (next >= 0 && next + 1 < end) {
        positions += next + 1
        next = value.text.indexOf('\n', next + 1)
    }
    val text = StringBuilder(value.text)
    positions.asReversed().forEach { text.insert(it, indent) }
    fun move(offset: Int) = offset + positions.count { it <= offset } * indent.length
    return TextFieldValue(text.toString(), TextRange(move(value.selection.start), move(value.selection.end)))
}

/** Remove precisely the held image reference, not the shared JPEG or another occurrence. */
internal fun removePhotoReference(body: TextFieldValue, photo: DocumentBlock.Photo): TextFieldValue? {
    if (documentBlocks(body.text).none { it == photo }) return null
    val lineStart = body.text.lastIndexOf('\n', photo.start-1)+1
    val lineEnd = body.text.indexOf('\n',photo.end).let { if (it<0) body.text.length else it }
    val standalone = body.text.substring(lineStart,photo.start).isBlank() &&
        body.text.substring(photo.end,lineEnd).isBlank()
    val start = if (standalone) lineStart else photo.start
    val end = if (standalone) (lineEnd+1).coerceAtMost(body.text.length) else photo.end
    val text = body.text.removeRange(start,end)
    return TextFieldValue(text,remapSelection(body.text,text,body.selection))
}
