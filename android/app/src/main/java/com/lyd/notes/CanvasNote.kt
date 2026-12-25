package com.lyd.notes

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateRotation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.*

internal data class DrawingStroke(val tool: String, val color: Int, val points: List<Offset>)

private fun readDrawing(body: String): List<DrawingStroke> = runCatching {
    if (body.isBlank()) return emptyList()
    val values = JSONObject(body).getJSONArray("strokes")
    List(values.length()) { i ->
        val stroke = values.getJSONObject(i); val points = stroke.getJSONArray("points")
        DrawingStroke(stroke.getString("tool"), stroke.getInt("color"),
            List(points.length()) { j -> points.getJSONArray(j).let { Offset(it.getDouble(0).toFloat(), it.getDouble(1).toFloat()) } })
    }
}.getOrDefault(emptyList())

private fun writeDrawing(strokes: List<DrawingStroke>): String = JSONObject().put("strokes", JSONArray().apply {
    strokes.forEach { stroke ->
        put(JSONObject().put("tool", stroke.tool).put("color", stroke.color).put("points", JSONArray().apply {
            stroke.points.forEach { p -> put(JSONArray().put(round(p.x * 10.0) / 10.0).put(round(p.y * 10.0) / 10.0)) }
        }))
    }
}).toString()

private fun Offset.rotated(degrees: Float): Offset {
    val angle = degrees * PI / 180
    return Offset((x * cos(angle) - y * sin(angle)).toFloat(), (x * sin(angle) + y * cos(angle)).toFloat())
}

@Composable
internal fun CanvasNoteEditor(model: NotesModel, onDelete: () -> Unit) {
    var tool by remember { mutableStateOf("pen") }
    var color by remember { mutableIntStateOf(0xFF202124.toInt()) }
    var fingerDraw by remember { mutableStateOf(false) }
    var pan by remember(model.current?.id) { mutableStateOf(Offset.Zero) }
    var zoom by remember(model.current?.id) { mutableFloatStateOf(1f) }
    var rotation by remember(model.current?.id) { mutableFloatStateOf(0f) }
    var active by remember { mutableStateOf<DrawingStroke?>(null) }
    var tooLarge by remember { mutableStateOf(false) }
    val strokes = remember(model.body.text) { readDrawing(model.body.text) }
    val currentStrokes by rememberUpdatedState(strokes)
    val currentTool by rememberUpdatedState(tool)
    val currentColor by rememberUpdatedState(color)
    val touchDraw by rememberUpdatedState(fingerDraw)
    val busy by rememberUpdatedState(model.busy)
    fun commit(values: List<DrawingStroke>) {
        val data = writeDrawing(values)
        if (data.length <= 250_000) { model.body = TextFieldValue(data); tooLarge = false }
        else tooLarge = true
    }
    Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedTextField(model.title, { if (it.length <= 250) model.title = it },
            label = { Text("Canvas title") }, singleLine = true, modifier = Modifier.fillMaxWidth(), enabled = !model.busy)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (name in listOf("pen", "line", "rectangle", "ellipse")) {
                FilterChip(selected = tool == name, onClick = { tool = name },
                    label = { Text(name.replaceFirstChar { it.uppercase() }) })
            }
            for ((name, value) in listOf("Black" to 0xFF202124.toInt(), "Blue" to 0xFF1967D2.toInt(), "Red" to 0xFFD93025.toInt())) {
                FilterChip(selected = color == value, onClick = { color = value }, label = { Text(name) })
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = fingerDraw, onClick = { fingerDraw = !fingerDraw }, label = { Text("Finger drawing") })
            TextButton(onClick = { if (strokes.isNotEmpty()) commit(strokes.dropLast(1)) },
                enabled = strokes.isNotEmpty() && !model.busy) { Text("Undo stroke") }
            TextButton(onClick = { pan = Offset.Zero; rotation = 0f; zoom = 1f }) { Text("Reset view") }
        }
        Text("Use your pen to draw. Two fingers pan, zoom and rotate.", style = MaterialTheme.typography.bodySmall)
        if (tooLarge) Text("Canvas is full; undo some strokes before adding more.", color = MaterialTheme.colorScheme.error)
        Canvas(Modifier.weight(1f).fillMaxWidth().background(Color(0xFFFDFDF9))
            .pointerInput(Unit) {
                awaitEachGesture {
                    val first = awaitFirstDown(requireUnconsumed = false)
                    fun world(p: Offset) = (p - pan).rotated(-rotation) / zoom
                    var drawing = !busy && (first.type == PointerType.Stylus || touchDraw)
                    if (drawing) {
                        active = DrawingStroke(currentTool, currentColor, listOf(world(first.position)))
                        first.consume()
                    }
                    do {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.filter { it.pressed }
                        if (pressed.size >= 2) {
                            drawing = false; active = null
                            val before = event.calculateCentroid(useCurrent = false)
                            if (before.x.isFinite() && before.y.isFinite()) {
                                val anchor = world(before)
                                val delta = event.calculatePan()
                                zoom = (zoom * event.calculateZoom()).coerceIn(.15f, 8f)
                                rotation += event.calculateRotation()
                                pan = before + delta - (anchor * zoom).rotated(rotation)
                            }
                            event.changes.forEach { it.consume() }
                        } else if (drawing) {
                            val change = event.changes.firstOrNull { it.id == first.id }
                            if (change != null && change.pressed) {
                                val stroke = active
                                if (stroke != null) {
                                    val point = world(change.position)
                                    if (stroke.tool == "pen") {
                                        if (stroke.points.size < 4000 && (point - stroke.points.last()).getDistance() >= 1f) {
                                            active = stroke.copy(points = stroke.points + point)
                                        }
                                    } else active = stroke.copy(points = listOf(stroke.points.first(), point))
                                }
                                change.consume()
                            }
                        }
                    } while (event.changes.any { it.pressed })
                    if (drawing && !busy) active?.let { commit(currentStrokes + it) }
                    active = null
                }
            }) {
            withTransform({
                translate(pan.x, pan.y)
                rotate(rotation, pivot = Offset.Zero)
                scale(zoom, zoom, pivot = Offset.Zero)
            }) {
                for (stroke in strokes + listOfNotNull(active)) {
                    val points = stroke.points
                    if (points.isEmpty()) continue
                    val ink = Color(stroke.color)
                    val a = points.first(); val b = points.last()
                    val position = Offset(min(a.x, b.x), min(a.y, b.y))
                    val dimensions = Size(abs(a.x - b.x), abs(a.y - b.y))
                    val outline = Stroke(width = 3f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                    when (stroke.tool) {
                        "line" -> drawLine(ink, a, b, strokeWidth = 3f, cap = StrokeCap.Round)
                        "rectangle" -> drawRect(ink, position, dimensions, style = outline)
                        "ellipse" -> drawOval(ink, position, dimensions, style = outline)
                        else -> if (points.size == 1) drawCircle(ink, 1.5f, a) else {
                            val path = Path().apply { moveTo(a.x, a.y); points.drop(1).forEach { lineTo(it.x,it.y) } }
                            drawPath(path, ink, style = outline)
                        }
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (model.current != null) TextButton(onClick = onDelete, enabled = !model.busy) { Text("Delete") }
            Spacer(Modifier.weight(1f))
            Button(onClick = model::save, enabled = !model.busy) { Text(if(model.isLocal) "Save to folder" else "Save & sync") }
        }
    }
}
