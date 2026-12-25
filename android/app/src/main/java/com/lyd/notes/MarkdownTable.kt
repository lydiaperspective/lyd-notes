package com.lyd.notes

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp

private data class TableData(val start: Int, val end: Int, val cells: List<List<String>>, val widths: List<Float>)

private fun selectedTable(body: TextFieldValue): TableData? {
    val text = body.text
    val lines = text.split('\n')
    var offset = 0
    var lineIndex = 0
    for ((index, line) in lines.withIndex()) {
        if (body.selection.min <= offset + line.length) { lineIndex = index; break }
        offset += line.length + 1
    }
    fun pipe(line: String) = line.trim().startsWith("|") && line.trim().endsWith("|")
    if (!pipe(lines[lineIndex])) return null
    var first = lineIndex; var last = lineIndex
    while (first > 0 && pipe(lines[first - 1])) first--
    while (last < lines.lastIndex && pipe(lines[last + 1])) last++
    if (last - first < 1) return null
    fun cells(line: String) = line.trim().removePrefix("|").removeSuffix("|")
        .split(Regex("(?<!\\\\)\\|")).map { it.trim().replace("\\|", "|") }
    val separator = cells(lines[first + 1])
    if (!separator.all { it.matches(Regex(":?-{3,}:?")) }) return null
    val rows = (listOf(lines[first]) + lines.subList(first + 2, last + 1)).map(::cells)
    val count = rows.maxOf { it.size }
    val start = lines.take(first).sumOf { it.length + 1 }
    val end = lines.take(last + 1).sumOf { it.length + 1 } - 1
    return TableData(start, end, rows.map { it + List(count - it.size) { "" } },
        List(count) { i -> separator.getOrNull(i)?.count { it == '-' }?.let { if (it <= 3) 120f else (it*10f).coerceIn(80f,260f) } ?: 120f })
}

@Composable
internal fun MarkdownTableDialog(body: TextFieldValue, dismiss: () -> Unit, save: (TextFieldValue) -> Unit) {
    val original = remember(body.text, body.selection) { selectedTable(body) }
    var cells by remember { mutableStateOf(original?.cells ?: listOf(listOf("Column 1", "Column 2"), listOf("", ""))) }
    var widths by remember { mutableStateOf(original?.widths ?: List(cells.first().size) { 120f }) }
    var column by remember { mutableIntStateOf(0) }
    AlertDialog(onDismissRequest = dismiss, title = { Text(if (original == null) "Insert table" else "Edit table") },
        text = {
            Column(Modifier.heightIn(max = 450.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row {
                    TextButton(onClick = { cells = cells + listOf(List(cells.first().size) { "" }) }, enabled = cells.size < 50) { Text("+ Row") }
                    TextButton(onClick = {
                        cells = cells.mapIndexed { index, row -> row + if (index == 0) "Column ${row.size + 1}" else "" }
                        widths = widths + 120f
                    }, enabled = widths.size < 20) { Text("+ Column") }
                }
                Text("Column ${column + 1} editor width")
                Row {
                    TextButton(onClick = { column = (column - 1).coerceAtLeast(0) }, enabled = column > 0) { Text("Previous") }
                    TextButton(onClick = { column = (column + 1).coerceAtMost(widths.lastIndex) }, enabled = column < widths.lastIndex) { Text("Next") }
                }
                Slider(value = widths[column], onValueChange = { width -> widths = widths.mapIndexed { i, old -> if (i == column) width else old } }, valueRange = 80f..260f)
                Column(Modifier.horizontalScroll(rememberScrollState())) {
                    cells.forEachIndexed { rowIndex, row ->
                        Row {
                            row.forEachIndexed { colIndex, cell ->
                                OutlinedTextField(cell, { value ->
                                    cells = cells.mapIndexed { r, existing -> if (r == rowIndex)
                                        existing.mapIndexed { c, old -> if (c == colIndex) value else old } else existing }
                                }, singleLine = true, modifier = Modifier.width(widths[colIndex].dp),
                                    label = { Text(if (rowIndex == 0) "Header" else "${rowIndex + 1}, ${colIndex + 1}") })
                            }
                        }
                    }
                }
            }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } },
        confirmButton = {
            TextButton(onClick = {
                fun row(values: List<String>) = values.joinToString(" | ", "| ", " |") { it.replace("|", "\\|").replace("\n", " ") }
                val markdown = (listOf(row(cells.first()), row(widths.map { "-".repeat((it / 10).toInt().coerceIn(8,26)) })) + cells.drop(1).map(::row)).joinToString("\n")
                val start = original?.start ?: body.selection.min
                val end = original?.end ?: body.selection.max
                val insert = if (original == null) "\n\n$markdown\n\n" else markdown
                val result = body.text.replaceRange(start, end, insert)
                if (result.length <= 250_000) save(TextFieldValue(result, TextRange(start + insert.length)))
            }) { Text("Done") }
        })
}

internal sealed interface PreviewPart {
    data class Markdown(val value: String) : PreviewPart
    data class Table(val cells: List<List<String>>, val widths: List<Float>) : PreviewPart
}

internal fun previewParts(markdown: String): List<PreviewPart> {
    val result = mutableListOf<PreviewPart>()
    val pending = mutableListOf<String>()
    val lines = markdown.split('\n')
    var i = 0
    var offset = 0
    var fenced = false
    fun flush() {
        if (pending.isNotEmpty()) { result.add(PreviewPart.Markdown(pending.joinToString("\n"))); pending.clear() }
    }
    while (i < lines.size) {
        val line = lines[i]
        if (line.startsWith("```")) fenced = !fenced
        val table = if (!fenced && line.trim().startsWith("|") && line.trim().endsWith("|"))
            selectedTable(TextFieldValue(markdown,TextRange(offset)))?.takeIf { it.start==offset } else null
        if (table != null) {
            flush(); result.add(PreviewPart.Table(table.cells,table.widths))
            while (i < lines.size && offset <= table.end) { offset += lines[i].length+1; i++ }
        } else {
            pending.add(line); offset+=line.length+1; i++
        }
    }
    flush()
    return result
}

@Composable
internal fun TablePreview(part: PreviewPart.Table) {
    val border = MaterialTheme.colorScheme.outlineVariant
    Column(Modifier.horizontalScroll(rememberScrollState())) {
        part.cells.forEachIndexed { index,row ->
            Row(Modifier.height(IntrinsicSize.Min)) {
                row.forEachIndexed { col,value ->
                    Box(Modifier.width(part.widths[col].dp).fillMaxHeight().defaultMinSize(minHeight=42.dp)
                        .background(if(index==0) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surface)
                        .border(0.5.dp,border).padding(8.dp)) {
                        Text(value,fontWeight=if(index==0) androidx.compose.ui.text.font.FontWeight.Bold else androidx.compose.ui.text.font.FontWeight.Normal)
                    }
                }
            }
        }
    }
}
