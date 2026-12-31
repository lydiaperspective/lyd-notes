package com.lyd.notes

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private fun TextFieldValue.slice(start: Int, end: Int): TextFieldValue {
    fun local(offset: Int) = (offset - start).coerceIn(0, end - start)
    return TextFieldValue(text.substring(start, end), TextRange(local(selection.start), local(selection.end)),
        composition?.takeIf { it.min >= start && it.max <= end }?.let { TextRange(local(it.start), local(it.end)) })
}

private fun TextFieldValue.replaceSlice(start: Int, end: Int, value: TextFieldValue): TextFieldValue =
    TextFieldValue(text.replaceRange(start, end, value.text),
        TextRange(start + value.selection.start, start + value.selection.end),
        value.composition?.let { TextRange(start + it.start, start + it.end) })

private val languages = listOf("" to "Plain text", "bash" to "Shell / Bash", "python" to "Python",
    "kotlin" to "Kotlin", "javascript" to "JavaScript", "typescript" to "TypeScript", "json" to "JSON",
    "yaml" to "YAML", "xml" to "XML", "sql" to "SQL", "c" to "C", "cpp" to "C++",
    "rust" to "Rust", "java" to "Java", "gcode" to "G-code")

@Composable
private fun CodeCard(language: String, code: String, enabled: Boolean = true,
                     onLanguage: ((String) -> Unit)? = null,
                     spaces: Int = 2, onSpaces: ((Int) -> Unit)? = null,
                     onIndent: (() -> Unit)? = null, onExit: (() -> Unit)? = null,
                     content: @Composable () -> Unit) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    var languageMenu by remember { mutableStateOf(false) }
    var indentMenu by remember { mutableStateOf(false) }
    val label = languages.find { it.first.equals(language, true) }?.second ?: language.ifBlank { "Plain text" }
    val shape = RoundedCornerShape(14.dp)
    Surface(Modifier.fillMaxWidth().border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape),
        shape = shape, color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .48f)) {
        Column {
            Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .65f))
                .horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                if (onLanguage != null) Box {
                    TextButton(onClick = { languageMenu = true }, enabled = enabled) { Text("$label ▾") }
                    DropdownMenu(expanded = languageMenu, onDismissRequest = { languageMenu = false }) {
                        languages.forEach { (id, name) -> DropdownMenuItem(text = { Text(name) }, onClick = {
                            languageMenu = false; onLanguage(id)
                        }) }
                    }
                } else Text(label, Modifier.padding(10.dp), style = MaterialTheme.typography.labelMedium)
                if (onIndent != null && onSpaces != null) {
                    Box {
                        TextButton(onClick = { indentMenu = true }, enabled = enabled) { Text("$spaces spaces ▾") }
                        DropdownMenu(expanded = indentMenu, onDismissRequest = { indentMenu = false }) {
                            listOf(2, 4, 8).forEach { indent ->
                                DropdownMenuItem(text = { Text("$indent spaces") }, onClick = { onSpaces(indent); indentMenu = false })
                            }
                        }
                    }
                    TextButton(onClick = onIndent, enabled = enabled) { Text("Indent") }
                }
                TextButton(onClick = {
                    clipboard.setText(AnnotatedString(code))
                    Toast.makeText(context, "Code copied", Toast.LENGTH_SHORT).show()
                }) { Text("Copy") }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Box(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp)) { content() }
            if (onExit != null) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                TextButton(onClick = onExit, enabled = enabled, modifier = Modifier.align(Alignment.End).padding(end = 8.dp)) {
                    Text("Continue below ↓")
                }
            }
        }
    }
}

private fun styledCode(code: String, language: String, keyword: Color, comment: Color, string: Color): AnnotatedString {
    val lang = language.lowercase().substringBefore(' ')
    if (lang.isBlank() || lang == "text" || lang == "plaintext") return AnnotatedString(code)
    val commentPattern = when (lang) {
        "gcode" -> ";[^\n]*"
        "bash", "sh", "python", "py", "yaml", "yml" -> "#[^\n]*"
        "sql" -> "--[^\n]*"
        else -> "//[^\n]*"
    }
    val tokens = Regex("(\"(?:\\\\.|[^\"\\\\\n])*\"|'(?:\\\\.|[^'\\\\\n])*')|($commentPattern)|(\\b(?:fun|val|var|class|if|else|for|while|return|def|import|from|const|let|true|false|null|None|True|False|SELECT|FROM|WHERE|echo|sudo|G[0-9]+|M[0-9]+)\\b)")
    val result = AnnotatedString.Builder(code)
    tokens.findAll(code).forEach { match ->
        val color = when {
            match.groups[1] != null -> string
            match.groups[2] != null -> comment
            else -> keyword
        }
        result.addStyle(SpanStyle(color = color), match.range.first, match.range.last + 1)
    }
    return result.toAnnotatedString()
}

@Composable
private fun codeTransformation(language: String): VisualTransformation {
    val colors = MaterialTheme.colorScheme
    return remember(language, colors.primary, colors.onSurfaceVariant, colors.tertiary) {
        VisualTransformation { raw ->
            TransformedText(styledCode(raw.text, language, colors.primary, colors.onSurfaceVariant, colors.tertiary), OffsetMapping.Identity)
        }
    }
}

@Composable
internal fun CodePreview(code: String, language: String) {
    val colors = MaterialTheme.colorScheme
    CodeCard(language, code) {
        SelectionContainer {
            Text(styledCode(code, language, colors.primary, colors.onSurfaceVariant, colors.tertiary),
                Modifier.horizontalScroll(rememberScrollState()), fontFamily = FontFamily.Monospace,
                fontSize = 14.sp, lineHeight = 22.sp)
        }
    }
}

/** A single Markdown document presented as editable prose and dedicated code controls.
 * Selection is always expressed as offsets into the original Markdown for live sync. */
@Composable
internal fun NoteDocument(model: NotesModel, focusToken: Int, requestFocus: () -> Unit, sourceMode: Boolean,
                          photoContent: @Composable (DocumentBlock.Photo) -> Unit,
                          drawingContent: @Composable (DocumentBlock.Drawing) -> Unit,
                          onFollow: (String) -> Unit) {
    val body = model.body
    val blocks = remember(body.text, sourceMode) {
        if (sourceMode) listOf(DocumentBlock.Prose(0, body.text.length)) else documentBlocks(body.text)
    }
    val selected = blockAt(blocks, body.selection.start)
    val colors = MaterialTheme.colorScheme
    val keyboard = LocalSoftwareKeyboardController.current
    for ((index, block) in blocks.withIndex()) key(index, block::class) {
        val requester = remember { FocusRequester() }
        LaunchedEffect(focusToken) {
            if (focusToken > 0 && selected == index && (block is DocumentBlock.Prose || block is DocumentBlock.Code)) { requester.requestFocus(); keyboard?.show() }
        }
        when (block) {
            is DocumentBlock.Prose -> {
                val field = body.slice(block.start, block.end)
                val transformation = if (sourceMode) VisualTransformation.None else remember(field.selection, colors.primary) {
                    if (field.selection.collapsed) MarkdownVisualTransformation.atCaret(field.selection.start,colors.primary)
                    else MarkdownVisualTransformation.withLinkColor(colors.primary)
                }
                val links = remember(field.text,model.notes,sourceMode) {
                    if(sourceMode) emptyList() else noteLinks(field.text).filter { model.linkedNote(it.destination) != null }
                }
                var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
                val display = remember(field.text,transformation) { transformation.filter(AnnotatedString(field.text)) }
                val currentDisplay by rememberUpdatedState(display)
                val currentLayout by rememberUpdatedState(layout)
                val follow by rememberUpdatedState(onFollow)
                val linkModifier = if(links.isEmpty() || model.busy) Modifier else Modifier.pointerInput(field.text,links) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed=false,pass=PointerEventPass.Initial)
                        val position = down.position - Offset(0f,3.dp.toPx())
                        val hit = currentLayout?.let { linkAtPosition(it,currentDisplay.offsetMapping,links,position) }
                        if(hit != null) {
                            var moved = false
                            while(true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                val change = event.changes.firstOrNull { it.id==down.id } ?: break
                                if(event.changes.count { it.pressed } > 1 ||
                                    (change.position-down.position).getDistance() > viewConfiguration.touchSlop) moved=true
                                if(!change.pressed) {
                                    if(!moved && change.uptimeMillis-down.uptimeMillis < viewConfiguration.longPressTimeoutMillis) {
                                        change.consume()
                                        follow(hit.destination)
                                    }
                                    break
                                }
                            }
                        }
                    }
                }
                BasicTextField(field, onValueChange = { value ->
                    val previous = model.body
                    if (previous.text != body.text) return@BasicTextField
                    val adjusted = if (sourceMode || value.text == field.text) value else {
                        val before = blocks.getOrNull(index-1)
                        val after = blocks.getOrNull(index+1)
                        val needsLeading = before is DocumentBlock.Code || before is DocumentBlock.Table || before is DocumentBlock.Drawing ||
                            (before is DocumentBlock.Photo && (field.text.isEmpty() || field.text.startsWith("\n")))
                        val needsTrailing = after is DocumentBlock.Code || after is DocumentBlock.Table || after is DocumentBlock.Drawing ||
                            (after is DocumentBlock.Photo && (field.text.isEmpty() || field.text.endsWith("\n")))
                        val leading = if (needsLeading && !value.text.startsWith("\n")) "\n" else ""
                        val trailing = if (needsTrailing && !(leading + value.text).endsWith("\n")) "\n" else ""
                        TextFieldValue(leading + value.text + trailing, TextRange(value.selection.start + leading.length,
                            value.selection.end + leading.length), value.composition?.let {
                            TextRange(it.start + leading.length, it.end + leading.length)
                        })
                    }
                    val next = previous.replaceSlice(block.start, block.end, adjusted)
                    if (next.text.length <= 250_000) {
                        if (sourceMode) model.body = next else model.editBody(next)
                        if (!sourceMode && documentBlocks(model.body.text).size != blocks.size) requestFocus()
                    }
                }, modifier = Modifier.fillMaxWidth().heightIn(min = 28.dp).then(linkModifier).focusRequester(requester)
                    .onFocusChanged { state ->
                        if (state.isFocused && model.body.selection.start !in block.start..block.end)
                            model.body = model.body.copy(selection = TextRange(block.start + field.selection.start))
                    },
                    enabled = !model.busy, textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface,
                        fontSize = 17.sp, lineHeight = 26.sp), cursorBrush = SolidColor(colors.primary),
                    visualTransformation = transformation, onTextLayout = { layout = it },
                    decorationBox = { inner ->
                        Box(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                            if (body.text.isEmpty()) Text("Start writing…", color = colors.onSurfaceVariant,
                                style = MaterialTheme.typography.bodyLarge)
                            inner()
                        }
                    })
            }
            is DocumentBlock.Photo -> photoContent(block)
            is DocumentBlock.Drawing -> drawingContent(block)
            is DocumentBlock.Table -> {
                val table = block.data
                fun apply(next: TextFieldValue) {
                    if(model.body.text == body.text && next.text.length <= 250_000) model.body = next
                }
                RichTable(table,enabled=!model.busy,
                    onCellFocus={ if(model.body.selection.start !in table.start until table.end)
                        model.body=model.body.copy(selection=TextRange(table.start+1)) },
                    onCellChange={ row,col,value ->
                        val cells=table.cells.mapIndexed { r,existing ->
                            if(r==row) existing.mapIndexed { c,old -> if(c==col) value else old } else existing
                        }
                        apply(replaceTable(body,table,cells,table.separators))
                    },
                    onResize={ col,width -> apply(resizeTableColumn(body,table,col,width)) },
                    onAddRow={ apply(replaceTable(body,table,table.cells+listOf(List(table.widths.size){""}),table.separators)) },
                    onAddColumn={ apply(replaceTable(body,table,
                        table.cells.mapIndexed { row,values -> values+if(row==0) "Column ${values.size+1}" else "" },
                        table.separators+"------------")) })
            }
            is DocumentBlock.Code -> {
                val field = body.slice(block.contentStart, block.contentEnd)
                fun apply(value: TextFieldValue) {
                    if (model.body.text != body.text) return
                    val next = if (value.text == field.text) body.replaceSlice(block.contentStart, block.contentEnd, value)
                        else replaceCode(body, block, value)
                    if (next.text.length <= 250_000) model.body = next
                }
                fun indent(spaces: Int) {
                    apply(indentCode(field, spaces))
                    requestFocus()
                }
                var tabSpaces by rememberSaveable { mutableIntStateOf(2) }
                CodeCard(block.language, field.text, enabled = !model.busy,
                    onLanguage = { language -> model.body = setCodeLanguage(body, block, language); requestFocus() },
                    spaces = tabSpaces, onSpaces = { tabSpaces = it }, onIndent = { indent(tabSpaces) },
                    onExit = { if (body.text.length <= 249_998) { model.body = exitCodeBlock(body, block); requestFocus() } }) {
                    BasicTextField(field, onValueChange = { value ->
                        // Preserve indentation on a single Enter, not on a paste.
                        if (value.composition == null && value.selection.collapsed &&
                            value.text.length == field.text.length + 1 && value.text.getOrNull(value.selection.start - 1) == '\n') {
                            val cursor = value.selection.start
                            val previousLine = value.text.substring(0, cursor - 1).substringAfterLast('\n')
                            val leading = previousLine.takeWhile { it == ' ' || it == '\t' }
                            apply(TextFieldValue(value.text.replaceRange(cursor, cursor, leading), TextRange(cursor + leading.length)))
                        } else apply(value)
                    }, modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp).focusRequester(requester)
                        .onFocusChanged { state ->
                            if (state.isFocused && model.body.selection.start !in block.contentStart..block.contentEnd)
                                model.body = model.body.copy(selection = TextRange(block.contentStart + field.selection.start))
                        }
                        .onPreviewKeyEvent { event ->
                            if (event.key == Key.Tab && event.type == KeyEventType.KeyDown && !model.busy) {
                                indent(tabSpaces); true
                            } else false
                        }, enabled = !model.busy, textStyle = MaterialTheme.typography.bodyMedium.copy(
                        fontFamily = FontFamily.Monospace, fontSize = 14.sp, lineHeight = 22.sp, color = colors.onSurface),
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(autoCorrectEnabled = false),
                        cursorBrush = SolidColor(colors.primary), visualTransformation = codeTransformation(block.language),
                        decorationBox = { inner -> Box {
                            if (field.text.isEmpty()) Text("Enter code", color = colors.onSurfaceVariant,
                                fontFamily = FontFamily.Monospace, fontSize = 14.sp)
                            inner()
                        } })
                }
            }
        }
    }
}
