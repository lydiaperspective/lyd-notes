package com.lyd.notes

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import kotlin.math.roundToInt

internal const val MIN_COLUMN_WIDTH = 80f
internal const val MAX_COLUMN_WIDTH = 480f

internal data class TableData(
    val start: Int, val end: Int,
    val cells: List<List<String>>, val separators: List<String>,
    val separatorStart: Int, val separatorEnd: Int
) {
    val widths: List<Float> get() = separators.map { marker ->
        val dashes = marker.count { it == '-' }
        if (dashes <= 3) 120f else (dashes * 10f).coerceIn(MIN_COLUMN_WIDTH, MAX_COLUMN_WIDTH)
    }
}
private fun pipeLine(line: String) = line.trim().startsWith("|") && line.trim().endsWith("|")
private fun tableCells(line: String): List<String> = line.trim().removePrefix("|").removeSuffix("|")
    .split(Regex("(?<!\\\\)\\|")).map { it.removePrefix(" ").removeSuffix(" ").replace("\\|", "|") }

/** Find an actual pipe table starting at a line boundary; unrelated prose is not consumed. */
internal fun markdownTableAt(text: String, start: Int): TableData? {
    if (start < 0 || start >= text.length || (start > 0 && text[start-1] != '\n')) return null
    fun lineEnd(offset: Int) = text.indexOf('\n', offset).let { if (it < 0) text.length else it }
    val headerEnd = lineEnd(start)
    val header = text.substring(start,headerEnd)
    if (headerEnd == text.length || !pipeLine(header) || header.startsWith("    ") || header.startsWith("\t")) return null
    val separatorStart = headerEnd+1
    val separatorEnd = lineEnd(separatorStart)
    val separatorLine = text.substring(separatorStart,separatorEnd)
    if (!pipeLine(separatorLine)) return null
    val headerCells = tableCells(header)
    val separators = tableCells(separatorLine).map { it.trim() }
    if (separators.size != headerCells.size || separators.isEmpty() ||
        !separators.all { it.matches(Regex(":?-{3,}:?")) }) return null
    val rows = mutableListOf(headerCells)
    var end = separatorEnd
    while (end < text.length) {
        val rowStart = end+1
        val rowEnd = lineEnd(rowStart)
        val row = text.substring(rowStart,rowEnd)
        if (!pipeLine(row)) break
        rows += tableCells(row)
        end = rowEnd
    }
    val count = rows.maxOf { it.size }
    return TableData(start,end,rows.map { it + List(count-it.size) { "" } },
        separators+List(count-separators.size) { "---" },separatorStart,separatorEnd)
}

internal fun selectedTable(body: TextFieldValue): TableData? =
    documentBlocks(body.text).filterIsInstance<DocumentBlock.Table>().firstOrNull {
        body.selection.min in it.start..it.end
    }?.data

private fun rowMarkdown(values: List<String>) = values.joinToString(" | ", "| ", " |") { it.replace("|","\\|").replace("\r"," ").replace("\n"," ") }
internal fun tableMarkdown(cells: List<List<String>>, separators: List<String>): String =
    (listOf(rowMarkdown(cells.first()),rowMarkdown(separators)) + cells.drop(1).map(::rowMarkdown)).joinToString("\n")

internal fun columnSeparator(old: String, width: Float): String =
    (if (old.startsWith(":")) ":" else "") +
        "-".repeat((width.coerceIn(MIN_COLUMN_WIDTH,MAX_COLUMN_WIDTH)/10).roundToInt()) +
        if (old.endsWith(":")) ":" else ""

internal fun replaceTable(body: TextFieldValue, original: TableData, cells: List<List<String>>,
                          separators: List<String>): TextFieldValue {
    val replacement = tableMarkdown(cells,separators)
    val text = body.text.replaceRange(original.start,original.end,replacement)
    return TextFieldValue(text,TextRange((original.start+1).coerceAtMost(text.length)))
}

internal fun resizeTableColumn(body: TextFieldValue, table: TableData, col: Int, width: Float): TextFieldValue {
    if (col !in table.separators.indices) return body
    val separators = table.separators.mapIndexed { i,old -> if(i==col) columnSeparator(old,width) else old }
    // For an ordinary rectangular table rewrite just the separator line, preserving
    // original cell bytes and minimizing concurrent edit conflicts.
    val actual = tableCells(body.text.substring(table.separatorStart,table.separatorEnd))
    if(actual.size != separators.size) return replaceTable(body,table,table.cells,separators)
    val old = body.text.substring(table.separatorStart,table.separatorEnd)
    val updated = rowMarkdown(separators) + if(old.endsWith("\r")) "\r" else ""
    val text = body.text.replaceRange(table.separatorStart,table.separatorEnd,updated)
    return TextFieldValue(text,remapSelection(body.text,text,body.selection))
}
