package com.lyd.notes

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp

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
                Slider(value = widths[column], onValueChange = { width -> widths = widths.mapIndexed { i, old -> if (i == column) width else old } }, valueRange = MIN_COLUMN_WIDTH..MAX_COLUMN_WIDTH)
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
                val markdown = tableMarkdown(cells, widths.mapIndexed { index, width ->
                    columnSeparator(original?.separators?.getOrNull(index) ?: "---", width)
                })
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

/** A real, editable grid embedded in the note. The resize gesture is local until
 * released, at which point the Markdown separator is updated once for live sync. */
@Composable
internal fun RichTable(
    table: TableData,
    enabled: Boolean,
    onCellFocus: () -> Unit,
    onCellChange: (Int, Int, String) -> Unit,
    onResize: (Int, Float) -> Unit,
    onAddRow: () -> Unit,
    onAddColumn: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val latestWidths by rememberUpdatedState(table.widths)
    val resize by rememberUpdatedState(onResize)
    var draftWidths by remember { mutableStateOf<List<Float>?>(null) }
    var dragging by remember { mutableIntStateOf(-1) }
    val widths = draftWidths ?: table.widths
    val border = colors.outlineVariant
    Surface(color = colors.surface, shape = androidx.compose.foundation.shape.RoundedCornerShape(10.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, border), modifier = Modifier.fillMaxWidth()) {
        Column {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onAddRow, enabled = enabled && table.cells.size < 50) { Text("+ Row") }
                TextButton(onClick = onAddColumn, enabled = enabled && table.widths.size < 20) { Text("+ Column") }
                Text("Drag column edges to resize", style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant, modifier = Modifier.padding(horizontal = 8.dp))
            }
            HorizontalDivider(color = border)
            Column(Modifier.horizontalScroll(rememberScrollState())) {
                table.cells.forEachIndexed { row,cells ->
                    Row(Modifier.height(IntrinsicSize.Min)) {
                        Box(Modifier.width(36.dp).fillMaxHeight().defaultMinSize(minHeight = 44.dp)
                            .background(colors.surfaceVariant).border(0.5.dp,border), contentAlignment = Alignment.Center) {
                            Text(if (row == 0) "#" else "$row", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                        }
                        cells.forEachIndexed { col,value -> key(row,col) {
                            val width = widths.getOrElse(col) { 120f }
                            Box(Modifier.width(width.dp).fillMaxHeight().defaultMinSize(minHeight = 44.dp)
                                .background(if (row==0) colors.primaryContainer.copy(alpha=.55f) else colors.surface)
                                .border(0.5.dp,border)) {
                                BasicTextField(value, onValueChange = { text -> onCellChange(row,col,text) },
                                    enabled = enabled, singleLine = true,
                                    textStyle = MaterialTheme.typography.bodyMedium.copy(color=colors.onSurface,
                                        fontWeight=if(row==0) FontWeight.SemiBold else FontWeight.Normal),
                                    cursorBrush = SolidColor(colors.primary),
                                    modifier = Modifier.fillMaxWidth().align(Alignment.CenterStart)
                                        .padding(start=8.dp,end=if(row==0) 28.dp else 8.dp,top=10.dp,bottom=10.dp)
                                        .onFocusChanged { if (it.isFocused) onCellFocus() })
                                if (row == 0) {
                                    Box(Modifier.align(Alignment.CenterEnd).width(26.dp).fillMaxHeight()
                                        .background(if(dragging==col) colors.primary.copy(alpha=.22f) else colors.surfaceVariant.copy(alpha=.45f))
                                        .semantics { contentDescription = "Drag to resize column ${col+1}" }
                                        .pointerInput(col,enabled,density) {
                                            if (enabled) detectHorizontalDragGestures(
                                                onDragStart = {
                                                    dragging = col
                                                    draftWidths = latestWidths
                                                },
                                                onDragEnd = {
                                                    val finalWidth = draftWidths?.getOrNull(col)
                                                    draftWidths = null; dragging = -1
                                                    if (finalWidth != null) resize(col,finalWidth)
                                                },
                                                onDragCancel = { draftWidths=null;dragging=-1 },
                                                onHorizontalDrag = { change, amount ->
                                                    change.consume()
                                                    draftWidths = draftWidths?.mapIndexed { i,w ->
                                                        if(i==col) (w+with(density) { amount.toDp().value }).coerceIn(MIN_COLUMN_WIDTH,MAX_COLUMN_WIDTH) else w
                                                    }
                                                }
                                            )
                                        }, contentAlignment = Alignment.Center) {
                                        Text("⋮", color=colors.primary, fontWeight=FontWeight.Bold)
                                    }
                                }
                            }
                        } }
                    }
                }
            }
        }
    }
}
