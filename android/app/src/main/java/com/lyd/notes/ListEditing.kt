package com.lyd.notes

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue

internal data class ListPrefix(val indent: String, val marker: String, val checked: String?, val length: Int) {
    fun next(): String {
        val number = marker.dropLast(1).toIntOrNull()
        val nextMarker = if (number != null) (number + 1L).coerceAtMost(999_999_999).toString() + marker.last() else marker
        return "$indent$nextMarker " + if (checked != null) "[ ] " else ""
    }
}

private val listPrefixPattern = Regex("^([ \\t]*)([-+*]|[0-9]{1,9}[.)])([ \\t]+)(?:\\[([ xX])\\]([ \\t]+))?")
internal fun listPrefix(line: String): ListPrefix? {
    val match = listPrefixPattern.find(line) ?: return null
    return ListPrefix(match.groupValues[1], match.groupValues[2], match.groups[4]?.value, match.value.length)
}

/**
 * Apply list continuation after inline-format repair so an Enter inside bold/code
 * both closes formatting on the old line and creates a valid next list item.
 */
internal fun continueListOnEnter(previous: TextFieldValue, requested: TextFieldValue, repaired: TextFieldValue): TextFieldValue {
    if (!requested.selection.collapsed || requested.composition != null || !repaired.selection.collapsed) return repaired
    val a = previous.selection.min
    val b = previous.selection.max
    val cursor = requested.selection.start
    if (cursor == 0 || requested.text.getOrNull(cursor-1) != '\n') return repaired
    val start = previous.text.lastIndexOf('\n', a-1) + 1
    val end = previous.text.indexOf('\n', a).let { if (it < 0) previous.text.length else it }
    if (b > end) return repaired
    val oldLine = previous.text.substring(start, end)
    val prefix = listPrefix(oldLine) ?: return repaired
    if (a < start + prefix.length) return repaired
    // Exactly one new LF at the caret (possibly alongside IME autocorrection).
    // A paste containing several lines, navigation, or a change elsewhere is not Enter.
    if (requested.text.count { it == '\n' } != previous.text.count { it == '\n' } + 1) return repaired
    if (!requested.text.startsWith(previous.text.substring(0,start+prefix.length)) ||
        !requested.text.substring(cursor).startsWith(previous.text.substring(b,end)) ||
        !requested.text.endsWith(previous.text.substring(end))) return repaired
    if (documentBlocks(previous.text).any { it !is DocumentBlock.Prose && a in it.start until it.end }) return repaired
    val remaining = oldLine.substring(prefix.length,a-start) + previous.text.substring(b,end)
    if (remaining.isBlank()) {
        // The empty marker already occupies a new line: remove it and stay on that
        // same line as an ordinary paragraph, rather than adding another blank row.
        val result = previous.text.removeRange(start,end)
        return TextFieldValue(result,TextRange(start))
    }
    val repairedCursor = repaired.selection.start
    if (repairedCursor == 0 || repaired.text.getOrNull(repairedCursor-1) != '\n') return repaired
    val nextPrefix = prefix.next()
    return TextFieldValue(repaired.text.replaceRange(repairedCursor,repairedCursor,nextPrefix),
        TextRange(repairedCursor+nextPrefix.length))
}
