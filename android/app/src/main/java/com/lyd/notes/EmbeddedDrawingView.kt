package com.lyd.notes

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlin.math.*

@Composable
internal fun DrawingCard(data: String, editable: Boolean, onEdit: () -> Unit, onRemove: () -> Unit) {
    val document = remember(data) { readCanvas(data) }
    val shape = RoundedCornerShape(14.dp)
    var remove by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    Surface(Modifier.fillMaxWidth(),shape=shape,color=MaterialTheme.colorScheme.surfaceContainer,
        tonalElevation=1.dp) {
        Column {
            Row(Modifier.fillMaxWidth().padding(start=12.dp,end=4.dp),verticalAlignment=Alignment.CenterVertically) {
                Text("Drawing",Modifier.weight(1f),style=MaterialTheme.typography.labelMedium)
                if(editable && document!=null) WorkspaceIconButton("pen","Edit drawing",onClick=onEdit)
                if(editable) Box {
                    WorkspaceIconButton("more","Drawing actions") { menu=true }
                    DropdownMenu(expanded=menu,onDismissRequest={menu=false}) {
                        DropdownMenuItem(text={Text("Remove drawing",color=MaterialTheme.colorScheme.error)},
                            onClick={menu=false;remove=true})
                    }
                }
            }
            if(document==null) Text("This drawing cannot be read. Its original data is preserved.",
                Modifier.padding(12.dp),color=MaterialTheme.colorScheme.error)
            else {
                val pts=remember(document) { document.strokes.flatMap { it.points } }
                val minX=pts.minOfOrNull { it.x } ?: 0f
                val maxX=pts.maxOfOrNull { it.x } ?: 0f
                val minY=pts.minOfOrNull { it.y } ?: 0f
                val maxY=pts.maxOfOrNull { it.y } ?: 0f
                val margin=16.dp
                Box(Modifier.fillMaxWidth().heightIn(min=130.dp,max=390.dp).height(
                    ((maxY-minY).coerceAtLeast(150f)/1.5f+56f).coerceIn(160f,390f).dp
                ).clip(shape).then(if(editable) Modifier.clickable(onClick=onEdit) else Modifier)) {
                    Canvas(Modifier.fillMaxSize()) {
                        drawRect(Color(document.paper.color))
                        val padding=margin.toPx()
                        val fitScale=if(pts.isEmpty()) 1f else min(
                            (size.width-2*padding).coerceAtLeast(1f)/(maxX-minX).coerceAtLeast(40f),
                            (size.height-2*padding).coerceAtLeast(1f)/(maxY-minY).coerceAtLeast(40f)).coerceIn(.001f,1f)
                        val pan=if(pts.isEmpty()) Offset.Zero else Offset(size.width/2f,size.height/2f)-
                            Offset((minX+maxX)/2f,(minY+maxY)/2f)*fitScale
                        val a=(Offset.Zero-pan)/fitScale
                        val b=(Offset(size.width,size.height)-pan)/fitScale
                        clipRect {
                            withTransform({translate(pan.x,pan.y);scale(fitScale,fitScale,pivot=Offset.Zero)}) {
                                drawPaper(document.paper,floatArrayOf(a.x,a.y,b.x,b.y),fitScale)
                                document.strokes.forEach { drawInk(it) }
                            }
                        }
                    }
                    if(pts.isEmpty()) Text(if(editable) "Tap to draw" else "Blank drawing",
                        Modifier.align(Alignment.Center),color=if(Color(document.paper.color).red<.35f) Color.White else Color.DarkGray)
                }
            }
        }
    }
    if(remove) AlertDialog(onDismissRequest={remove=false},title={Text("Remove drawing?")},
        text={Text("This removes the drawing from the note.")},
        dismissButton={TextButton(onClick={remove=false}){Text("Cancel")}},
        confirmButton={TextButton(onClick={remove=false;onRemove()}){Text("Remove")}})
}

@Composable
internal fun InlineDrawingDialog(model: NotesModel) {
    val session=model.drawingSession ?: return
    var discard by remember(session.id) { mutableStateOf(false) }
    var blocked by remember(session.id) { mutableStateOf(false) }
    fun close() { if(session.initial!=session.draft) discard=true else model.cancelDrawing() }
    Dialog(onDismissRequest={close()},properties=DialogProperties(usePlatformDefaultWidth=false,
        decorFitsSystemWindows=false,dismissOnClickOutside=false)) {
        val view=LocalView.current
        val portrait=portraitCanvasWindow()
        val dark=isSystemInDarkTheme()
        DisposableEffect(view,portrait,dark) {
            val window=(view.parent as? DialogWindowProvider)?.window
            val controller=window?.let { WindowCompat.getInsetsController(it,it.decorView) }
            controller?.systemBarsBehavior=WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (portrait) {
                controller?.isAppearanceLightStatusBars = !dark
                controller?.isAppearanceLightNavigationBars = !dark
                controller?.show(WindowInsetsCompat.Type.systemBars())
            } else controller?.hide(WindowInsetsCompat.Type.systemBars())
            onDispose { controller?.show(WindowInsetsCompat.Type.systemBars()) }
        }
        Surface(Modifier.fillMaxSize(),color=MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().canvasSafeDrawing(portrait)) {
                if(blocked) Surface(color=MaterialTheme.colorScheme.errorContainer) {
                    Column(Modifier.fillMaxWidth().padding(12.dp)) {
                        Text("Could not apply this drawing. It may have changed on another device, or the note is at its size limit.")
                        if(session.original!=null) TextButton(onClick={if(model.finishDrawing(true)) blocked=false}){Text("Insert as a new drawing")}
                        TextButton(onClick={blocked=false}){Text("Keep editing")}
                    }
                }
                Box(Modifier.weight(1f)) {
                    CanvasStudio(session.draft,{model.drawingSession?.draft.orEmpty()},model::updateDrawing,model.busy,
                        "Handwriting",true,{close()},
                        { if(!model.finishDrawing()) blocked=true },embedded=true)
                }
            }
        }
        if(discard) AlertDialog(onDismissRequest={discard=false},title={Text("Discard drawing changes?")},
            text={Text("The previous note content will be kept.")},
            dismissButton={TextButton(onClick={discard=false}){Text("Keep drawing")}},
            confirmButton={TextButton(onClick={model.cancelDrawing()}){Text("Discard")}})
    }
}
