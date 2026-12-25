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
internal fun markdownShortcut(previous: TextFieldValue, next: TextFieldValue): TextFieldValue {
    if (next.composition != null || !next.selection.collapsed) return next
    val cursor = next.selection.start
    val lineStart = next.text.lastIndexOf('\n', (cursor - 1).coerceAtLeast(-1)) + 1
    val prefix = next.text.substring(lineStart, cursor)
    if (prefix == "``` " && next.text.length == previous.text.length + 1) {
        val replacement = "```\n\n```"
        return TextFieldValue(next.text.replaceRange(lineStart, cursor, replacement), TextRange(lineStart + 4))
    }
    val beforeLine = next.text.substring(0,lineStart)
    val insideFence = beforeLine.lineSequence().count { it.startsWith("```") } % 2 != 0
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
        previous.selection.start == cursor + 1 && prefix.matches(Regex("#{1,6}")) &&
        previous.text.getOrNull(cursor) == ' ' &&
        (next.text.getOrNull(cursor) == null || next.text.getOrNull(cursor) == '\n')) {
        return TextFieldValue(next.text.removeRange(lineStart, cursor), TextRange(lineStart))
    }
    return next
}

internal object MarkdownVisualTransformation : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val raw = text.text
        val hidden = BooleanArray(raw.length)
        val styles = mutableListOf<Triple<Int, Int, SpanStyle>>()
        var start = 0
        var fenced = false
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
                val inline = Regex("(\\*\\*[^*]+\\*\\*|~~[^~]+~~|_[^_]+_|`[^`]+`)")
                inline.findAll(line).forEach { match ->
                    val style = when {
                        match.value.startsWith("**") -> SpanStyle(fontWeight = FontWeight.Bold)
                        match.value.startsWith("~~") -> SpanStyle(textDecoration = TextDecoration.LineThrough)
                        match.value.startsWith("_") -> SpanStyle(fontStyle = FontStyle.Italic)
                        else -> SpanStyle(fontFamily = FontFamily.Monospace)
                    }
                    styles.add(Triple(start + match.range.first, start + match.range.last + 1, style))
                }
            }
            start = end + 1
        }
        val forward = IntArray(raw.length + 1)
        val output = AnnotatedString.Builder()
        for (i in raw.indices) {
            forward[i] = output.length
            if (!hidden[i]) output.append(raw[i])
        }
        forward[raw.length] = output.length
        val reverse = IntArray(output.length + 1)
        for (i in forward.indices) reverse[forward[i]] = i
        for ((a, b, style) in styles) {
            if (forward[a] < forward[b]) output.addStyle(style, forward[a], forward[b])
        }
        return TransformedText(output.toAnnotatedString(), object : OffsetMapping {
            override fun originalToTransformed(offset: Int) = forward[offset]
            override fun transformedToOriginal(offset: Int) = reverse[offset]
        })
    }
}
