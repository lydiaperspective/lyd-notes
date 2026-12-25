package com.lyd.notes

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.sp

/** Keep portable Markdown as the source of truth; format only the displayed editor text. */
internal fun markdownShortcut(previous: TextFieldValue, next: TextFieldValue): TextFieldValue =
    InlineMarkdownInput().edit(previous, next)

internal fun basicMarkdownShortcut(previous: TextFieldValue, next: TextFieldValue): TextFieldValue {
    if (next.composition != null || !next.selection.collapsed) return next
    val cursor = next.selection.start
    val lineStart = next.text.lastIndexOf('\n', cursor - 1) + 1
    val prefix = next.text.substring(lineStart, cursor)
    val insideFence = documentBlocks(next.text).any { it is DocumentBlock.Code && cursor in it.contentStart..it.contentEnd }
    if (!insideFence && prefix == "``` " && next.text.length == previous.text.length + 1) {
        val replacement = "```\n\n```" + if (cursor < next.text.length && next.text[cursor] != '\n') "\n" else ""
        return TextFieldValue(next.text.replaceRange(lineStart, cursor, replacement), TextRange(lineStart + 4))
    }
    if (!insideFence && next.text.length == previous.text.length + 1 && prefix.endsWith(" ")) {
        for (marker in listOf("**", "~~", "_", "`")) {
            val opening = prefix.dropLast(1)
            if (opening.endsWith(marker)) {
                val start = cursor - marker.length - 1
                if (start >= lineStart && (start == lineStart || next.text[start-1].isWhitespace())) {
                    return TextFieldValue(next.text.replaceRange(start,cursor,marker+marker), TextRange(start+marker.length))
                }
            }
        }
    }
    if (previous.selection.collapsed && previous.text.length == next.text.length + 1 &&
        previous.selection.start == cursor + 1) {
        val before = previous.selection.start
        for (marker in listOf("**","~~","_","`")) {
            val start = before-marker.length; val end = before+marker.length
            if (start >= 0 && end <= previous.text.length && previous.text.substring(start,end) == marker+marker) {
                return TextFieldValue(previous.text.removeRange(start,end), TextRange(start))
            }
        }
    }
    // An empty formatted heading keeps its Markdown prefix until backspace removes the space.
    if (previous.selection.collapsed && previous.text.length == next.text.length + 1 &&
        previous.selection.start == cursor + 1 && prefix.matches(Regex("(?:#{1,6}|[-+*](?: \\[([ xX])\\])?|[0-9]+[.)]|>)")) &&
        previous.text.getOrNull(cursor) == ' ' &&
        (next.text.getOrNull(cursor) == null || next.text.getOrNull(cursor) == '\n')) {
        return TextFieldValue(next.text.removeRange(lineStart, cursor), TextRange(lineStart))
    }
    return next
}

internal object MarkdownVisualTransformation : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText = render(text, null,Color.Unspecified)
    fun atCaret(caret: Int, linkColor: Color = Color.Unspecified): VisualTransformation = VisualTransformation { render(it, caret,linkColor) }
    fun withLinkColor(color: Color): VisualTransformation = VisualTransformation { render(it,null,color) }
    private fun render(text: AnnotatedString, caret: Int?, linkColor: Color): TransformedText {
        val raw = text.text
        val hidden = BooleanArray(raw.length)
        val replacements = mutableMapOf<Int, Char>()
        val styles = mutableListOf<Triple<Int, Int, SpanStyle>>()
        var start = 0
        var fenced = false
        var caretInInline = false
        for (line in raw.split('\n')) {
            val end = start + line.length
            if (line.startsWith("```")) {
                for (i in start until (start + 3).coerceAtMost(end)) hidden[i] = true
                fenced = !fenced
            } else if (fenced) {
                styles.add(Triple(start, end, SpanStyle(fontFamily = FontFamily.Monospace,
                    background = Color.Gray.copy(alpha = .12f))))
            } else {
                val heading = Regex("^#{1,6} ").find(line)
                if (heading != null) {
                    val prefix = heading.value.length
                    for (i in start until start + prefix) hidden[i] = true
                    styles.add(Triple(start + prefix, end, SpanStyle(fontWeight = FontWeight.Bold,
                        fontSize = (30 - (prefix - 2) * 2).coerceAtLeast(18).sp)))
                }
                if (heading == null) {
                    val list = listPrefix(line)
                    if (list != null) {
                        val at = start + list.indent.length
                        if (list.checked != null || list.marker.length == 1) {
                            replacements[at] = when (list.checked) { " " -> '☐'; "x", "X" -> '☑'; else -> '•' }
                            for (i in at+1 until start+list.length-1) hidden[i] = true
                        }
                    }
                    val quote = Regex("^> ").find(line)
                    if (quote != null) replacements[start] = '│'
                }
                inlinePairs(line, start).forEach { pair ->
                    // Empty toolbar pairs are placeholders only while the caret sits inside.
                    if (pair.contentStart == pair.contentEnd && caret != pair.contentStart) return@forEach
                    if (caret != null && caret in pair.start..pair.end) caretInInline = true
                    val style = when (pair.opening) {
                        "**", "__" -> SpanStyle(fontWeight = FontWeight.Bold)
                        "~~" -> SpanStyle(textDecoration = TextDecoration.LineThrough)
                        "_", "*" -> SpanStyle(fontStyle = FontStyle.Italic)
                        "[" -> SpanStyle(color=linkColor,textDecoration = TextDecoration.Underline)
                        else -> SpanStyle(fontFamily = FontFamily.Monospace)
                    }
                    for (i in pair.start until pair.contentStart) hidden[i] = true
                    for (i in pair.contentEnd until pair.end) hidden[i] = true
                    styles.add(Triple(pair.contentStart, pair.contentEnd, style))
                }
            }
            start = end + 1
        }
        val forward = IntArray(raw.length + 1)
        val output = AnnotatedString.Builder()
        for (i in raw.indices) {
            forward[i] = output.length
            if (!hidden[i]) output.append(replacements[i] ?: raw[i])
        }
        forward[raw.length] = output.length
        val reverse = IntArray(output.length + 1)
        for (i in forward.indices) reverse[forward[i]] = i
        // Hidden closing markers map multiple source offsets to one displayed caret.
        // Preserve the actual active caret (especially immediately before a closer).
        if (caretInInline && caret != null && caret in forward.indices) reverse[forward[caret]] = caret
        for ((a, b, style) in styles) {
            if (forward[a] < forward[b]) output.addStyle(style, forward[a], forward[b])
        }
        return TransformedText(output.toAnnotatedString(), object : OffsetMapping {
            override fun originalToTransformed(offset: Int) = forward[offset]
            override fun transformedToOriginal(offset: Int) = reverse[offset]
        })
    }
}

/** Change the paragraph at the cursor instead of inserting a second paragraph mid-line. */
internal fun paragraphStyle(body: TextFieldValue, marker: String): TextFieldValue {
    val start = body.text.lastIndexOf('\n', body.selection.min - 1) + 1
    val end = body.text.indexOf('\n', start).let { if (it < 0) body.text.length else it }
    val line = body.text.substring(start, end)
    val existing = Regex("^(?:#{1,6} |[-+*] (?:\\[([ xX])\\] )?|[0-9]+[.)] |> )").find(line)?.value.orEmpty()
    val replacement = marker + line.removePrefix(existing)
    val updated = body.text.replaceRange(start, end, replacement)
    fun move(offset: Int): Int = when {
        offset <= start + existing.length -> start + marker.length
        else -> offset + marker.length - existing.length
    }
    return TextFieldValue(updated, TextRange(move(body.selection.start), move(body.selection.end)))
}
