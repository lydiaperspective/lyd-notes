package com.lyd.notes

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue

/** The actual Markdown delimiter range, shared by the rich display and edit handling. */
internal data class InlinePair(
    val start: Int, val contentStart: Int, val contentEnd: Int, val end: Int,
    val opening: String, val closing: String
) {
    val trimsEdges: Boolean get() = opening in listOf("**", "__", "*", "_", "~~")
    fun contains(selection: TextRange) = selection.min >= contentStart && selection.max <= contentEnd
}

// The rich editor supports these non-overlapping inline forms. Code takes precedence
// over emphasis inside a code span; source mode remains available for complex Markdown.
private val inlinePattern = Regex("(?<!\\\\)(?:`([^`\\n]*)`|\\*\\*([^*\\n]*)\\*\\*|__([^_\\n]*)__|~~([^~\\n]*)~~|_([^_\\n]*)_|(?<!\\*)\\*([^*\\n]*)\\*(?!\\*)|(?<!!)\\[([^]\\n]*)]\\(([^)\\n]*)\\))")

internal fun inlinePairs(line: String, offset: Int = 0): List<InlinePair> =
    inlinePattern.findAll(line).mapNotNull { match ->
        val group = (1..7).firstOrNull { match.groups[it] != null }?.let { match.groups[it] } ?: return@mapNotNull null
        val start = offset + match.range.first
        val end = offset + match.range.last + 1
        val a = offset + group.range.first
        val b = offset + group.range.last + 1
        InlinePair(start, a, b, end, line.substring(match.range.first, group.range.first),
            line.substring(group.range.last + 1, match.range.last + 1))
    }.toList()

private fun pairAt(value: TextFieldValue): InlinePair? {
    val cursor = value.selection.min
    if (documentBlocks(value.text).any { it !is DocumentBlock.Prose && cursor in it.start until it.end }) return null
    val start = value.text.lastIndexOf('\n', cursor - 1) + 1
    val end = value.text.indexOf('\n', cursor).let { if (it < 0) value.text.length else it }
    if (value.selection.max > end) return null
    return inlinePairs(value.text.substring(start, end), start).firstOrNull { it.contains(value.selection) }
}

private fun horizontalSpace(c: Char) = c == ' ' || c == '\t'

/** Recognize an actual insertion/replacement at the prior caret, not a paste elsewhere,
 * a selection movement, a remote update or an IME rewrite of unrelated text. */
private fun insertion(previous: TextFieldValue, next: TextFieldValue): String? {
    val a = previous.selection.min
    val b = previous.selection.max
    if (!next.selection.collapsed) return null
    val cursor = next.selection.start
    if (cursor < a || cursor > next.text.length) return null
    if (previous.text.substring(0,a) != next.text.substring(0,a) ||
        previous.text.substring(b) != next.text.substring(cursor)) return null
    return next.text.substring(a, cursor)
}

private fun wrapped(pair: InlinePair, content: String): String {
    if (content.isEmpty()) return ""
    if (!pair.trimsEdges) return pair.opening + content + pair.closing
    val leading = content.takeWhile(::horizontalSpace)
    val remaining = content.drop(leading.length)
    val trailing = remaining.takeLastWhile(::horizontalSpace)
    val inner = remaining.dropLast(trailing.length)
    return if (inner.isEmpty()) content else leading + pair.opening + inner + pair.closing + trailing
}

/**
 * Adjacent whitespace cannot close a CommonMark emphasis delimiter. Keep it outside the
 * delimiter while remembering the typing intent. When the next word arrives, move that
 * whitespace back between the formatted words. This keeps saved Markdown valid even if
 * realtime sync runs while the user pauses after a space.
 */
internal class InlineMarkdownInput {
    private data class Pending(val pair: InlinePair, val expected: TextFieldValue)
    private var pending: Pending? = null

    fun reset() { pending = null }

    fun edit(previous: TextFieldValue, next: TextFieldValue): TextFieldValue {
        val repaired = editInline(previous, next)
        val continued = continueListOnEnter(previous, next, repaired)
        if (continued != repaired) pending = null
        return continued
    }

    private fun editInline(previous: TextFieldValue, next: TextFieldValue): TextFieldValue {
        val parked = pending?.takeIf {
            it.expected.text == previous.text && it.expected.selection == previous.selection
        }
        pending = null
        if (parked != null) {
            val pair = parked.pair
            val cursor = previous.selection.start
            if (next.text == previous.text && next.selection == previous.selection) {
                pending = parked.copy(expected = next)
                return next
            }
            val added = insertion(previous, next)
            if (added != null && added.isNotEmpty()) {
                if (added.all(::horizontalSpace)) {
                    pending = parked.copy(expected = next)
                    return next
                }
                if ('\n' !in added && '\r' !in added) {
                    val content = previous.text.substring(pair.contentStart, pair.contentEnd) +
                        previous.text.substring(pair.end, cursor) + added
                    val trailing = content.takeLastWhile(::horizontalSpace)
                    val inner = content.dropLast(trailing.length)
                    val closingAt = pair.contentStart + inner.length
                    val replacement = pair.opening + inner + pair.closing + trailing
                    val end = pair.start + replacement.length
                    val text = previous.text.replaceRange(pair.start, cursor, replacement)
                    val newCursor = if (trailing.isEmpty()) closingAt else end
                    // If the IME is composing the new word, remap its range as well.
                    val composition = next.composition?.takeIf {
                        trailing.isEmpty() && it.min >= cursor && it.max <= next.selection.start
                    }?.let { TextRange(it.start - pair.closing.length, it.end - pair.closing.length) }
                    val result = TextFieldValue(text, TextRange(newCursor), composition)
                    if (trailing.isNotEmpty()) pending = Pending(pair.copy(contentEnd = closingAt, end = closingAt + pair.closing.length), result)
                    return result
                }
                // Enter after a parked space leaves the intact closing delimiter on the old line.
                return next
            }
            // Backspace through parked spaces, then return the caret inside the pair.
            val newCursor = next.selection.start
            if (next.selection.collapsed && newCursor in pair.end until cursor &&
                next.text == previous.text.removeRange(newCursor, cursor)) {
                if (newCursor == pair.end) return next.copy(selection = TextRange(pair.contentEnd))
                pending = parked.copy(expected = next)
                return next
            }
        }

        val pair = pairAt(previous) ?: return basicMarkdownShortcut(previous, next)
        if (next.text == previous.text) return next
        val a = previous.selection.min
        val b = previous.selection.max
        val added = insertion(previous, next)

        // Enter splits formatting without ever leaving a dangling closing marker. If
        // there is existing text to the right, it receives its own intact pair.
        if (added == "\n" || added == "\r\n") {
            val left = wrapped(pair, previous.text.substring(pair.contentStart, a))
            val right = wrapped(pair, previous.text.substring(b, pair.contentEnd))
            val replacement = left + added + right
            return TextFieldValue(previous.text.replaceRange(pair.start, pair.end, replacement),
                TextRange(pair.start + left.length + added.length))
        }

        if (pair.contentStart == pair.contentEnd && previous.selection.collapsed &&
            next.selection.collapsed && next.selection.start == a - 1 &&
            next.text == previous.text.removeRange(a - 1, a)) {
            return TextFieldValue(previous.text.removeRange(pair.start, pair.end), TextRange(pair.start))
        }

        // Some soft keyboards replace their composing word while inserting a space
        // or Enter. Detect the unchanged opener/closer, rather than assuming the edit
        // touched only the previous caret.
        val prefix = previous.text.substring(0, pair.contentStart)
        val suffix = previous.text.substring(pair.contentEnd)
        val newEnd = next.text.length - suffix.length
        val editedContent = if (newEnd >= pair.contentStart && next.text.startsWith(prefix) &&
            next.text.endsWith(suffix) && next.selection.collapsed &&
            next.selection.start in pair.contentStart..newEnd)
            next.text.substring(pair.contentStart, newEnd) else null
        if (editedContent != null && '\n' in editedContent) {
            val cursor = next.selection.start - pair.contentStart
            val output = StringBuilder()
            var mapped = -1
            var start = 0
            fun appendLine(end: Int) {
                val line = editedContent.substring(start, end)
                val formatted = wrapped(pair, line)
                if (cursor in start..end && mapped < 0) {
                    val local = cursor - start
                    val leading = if (pair.trimsEdges) line.takeWhile(::horizontalSpace).length else 0
                    val trailing = if (pair.trimsEdges) line.drop(leading).takeLastWhile(::horizontalSpace).length else 0
                    val innerEnd = line.length - trailing
                    mapped = output.length + when {
                        local == 0 || formatted == line || local < leading -> local
                        local <= innerEnd -> pair.opening.length + local
                        else -> pair.opening.length + pair.closing.length + local
                    }
                }
                output.append(formatted)
            }
            for (newline in Regex("\\r?\\n").findAll(editedContent)) {
                appendLine(newline.range.first)
                output.append(newline.value)
                start = newline.range.last + 1
                if (cursor == start) mapped = output.length
            }
            appendLine(editedContent.length)
            return TextFieldValue(previous.text.replaceRange(pair.start, pair.end, output.toString()),
                TextRange(pair.start + if (mapped >= 0) mapped else output.length))
        }
        if (pair.trimsEdges && editedContent != null && editedContent.isNotEmpty()) {
            val cursor = next.selection.start - pair.contentStart
            val leading = editedContent.takeWhile(::horizontalSpace)
            // A space at the beginning must precede the opener, not invalidate it.
            if (leading.isNotEmpty() && cursor <= leading.length) {
                val replacement = leading + pair.opening + editedContent.drop(leading.length) + pair.closing
                return TextFieldValue(previous.text.replaceRange(pair.start, pair.end, replacement),
                    TextRange(pair.start + leading.length + pair.opening.length))
            }
            if (cursor == editedContent.length) {
                val trailing = editedContent.takeLastWhile(::horizontalSpace)
                val inner = editedContent.dropLast(trailing.length)
                if (trailing.isNotEmpty() && inner.isNotBlank() && leading.isEmpty()) {
                    val closingAt = pair.contentStart + inner.length
                    val replacement = pair.opening + inner + pair.closing + trailing
                    val result = TextFieldValue(previous.text.replaceRange(pair.start, pair.end, replacement),
                        TextRange(pair.start + replacement.length))
                    pending = Pending(pair.copy(contentEnd = closingAt, end = closingAt + pair.closing.length), result)
                    return result
                }
            }
        }
        // Do not interpret literal marker-like text or spaces inside an existing pair
        // as a brand-new shortcut. Code and link labels can contain edge whitespace.
        return next
    }
}
