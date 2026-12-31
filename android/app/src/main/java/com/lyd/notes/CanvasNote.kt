package com.lyd.notes

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateRotation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.*

private data class PenOptions(val width: Float, val opacity: Float, val pressure: Boolean, val sensitivity: Float, val stabilize: Boolean)
private val inkColors = listOf(0xFF202124,0xFFF3F4EE,0xFF4776E6,0xFF40BDA4,0xFFD65475,0xFFE9A93E,0xFF9164D8,0xFFDC4437).map { it.toInt() }

@Composable
internal fun CanvasNoteEditor(model: NotesModel, fullscreen: Boolean, onFullscreenChange: (Boolean) -> Unit, onDelete: () -> Unit, onBack: () -> Unit) {
    val status=when { model.busy -> "Saving…"; model.dirty -> "Unsaved"; model.current==null -> "Draft"; else -> "Saved" }
    CanvasStudio(model.body.text, { model.body.text }, { model.body=TextFieldValue(it) }, model.busy,
        status, fullscreen, onFullscreenChange, { model.save() }, title=model.title,
        onTitleChange={ model.title=it }, onDelete=onDelete.takeIf { model.current!=null }, onBack=onBack)
}

@Composable
internal fun CanvasStudio(body: String, readBody: () -> String, onBodyChange: (String) -> Unit,
    busy: Boolean, status: String, fullscreen: Boolean, onFullscreenChange: (Boolean) -> Unit,
    onSave: () -> Unit, title: String? = null, onTitleChange: (String) -> Unit = {},
    onDelete: (() -> Unit)? = null, embedded: Boolean = false, onBack: (() -> Unit)? = null) {
    val darkTheme=isSystemInDarkTheme()
    val defaultPaper=remember { CanvasPaper.fresh(darkTheme) }
    val parsed=remember(body) { readCanvas(body,defaultPaper) }
    val document=parsed ?: CanvasDocument(paper=defaultPaper)
    val editable=parsed!=null && !busy
    val latestDoc by rememberUpdatedState(document)
    val latestEditable by rememberUpdatedState(editable)
    val latestReadBody by rememberUpdatedState(readBody)
    val latestChange by rememberUpdatedState(onBodyChange)
    var tool by rememberSaveable { mutableStateOf("pen") }
    var color by rememberSaveable { mutableStateOf(if(Color(document.paper.color).luminance()<.3f) 0xFFF3F4EE.toInt() else 0xFF202124.toInt()) }
    var penWidth by rememberSaveable { mutableStateOf(3f) }
    var penOpacity by rememberSaveable { mutableStateOf(1f) }
    var markerWidth by rememberSaveable { mutableStateOf(18f) }
    var markerOpacity by rememberSaveable { mutableStateOf(.35f) }
    var pressure by rememberSaveable { mutableStateOf(true) }
    var sensitivity by rememberSaveable { mutableStateOf(.65f) }
    var stabilize by rememberSaveable { mutableStateOf(false) }
    // Phones are normally touch-only; keep stylus-first behavior on tablets.
    val phone = LocalConfiguration.current.smallestScreenWidthDp < 600
    var fingerDraw by rememberSaveable { mutableStateOf(phone) }
    var collapsed by rememberSaveable { mutableStateOf(false) }
    var rightRail by rememberSaveable { mutableStateOf(false) }
    var dialog by remember { mutableStateOf("") }
    var moreTools by remember { mutableStateOf(false) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var rotation by remember { mutableFloatStateOf(0f) }
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    var active by remember { mutableStateOf<DrawingStroke?>(null) }
    var erased by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var undo by remember { mutableStateOf<List<CanvasDocument>>(emptyList()) }
    var redo by remember { mutableStateOf<List<CanvasDocument>>(emptyList()) }
    var error by remember { mutableStateOf("") }
    val latestTool by rememberUpdatedState(tool)
    val latestColor by rememberUpdatedState(color)
    val latestFinger by rememberUpdatedState(fingerDraw)
    val latestOptions by rememberUpdatedState(PenOptions(if(tool=="marker") markerWidth else penWidth,
        if(tool=="marker") markerOpacity else penOpacity, pressure && tool=="pen",sensitivity,stabilize))
    val density=LocalDensity.current.density
    val gestureDensity by rememberUpdatedState(density)
    fun apply(value: CanvasDocument, record: Boolean=true): Boolean {
        if(!latestEditable) return false
        val before=readCanvas(latestReadBody(),defaultPaper) ?: return false
        if(before==value&&latestReadBody().isNotBlank()) return true
        val data=writeCanvas(value)
        if(data.length>250_000 || value.strokes.size>5000) { error="Canvas is full. Undo or erase a stroke before adding more.";return false }
        if(record) { undo=(undo+before).takeLast(32);redo=emptyList() }
        latestChange(data);error="";return true
    }
    fun undoStroke() {
        val target=undo.lastOrNull() ?: return
        val before=readCanvas(latestReadBody(),defaultPaper) ?: return
        if(apply(target,false)) { undo=undo.dropLast(1);redo=(redo+before).takeLast(32) }
    }
    fun redoStroke() {
        val target=redo.lastOrNull() ?: return
        val before=readCanvas(latestReadBody(),defaultPaper) ?: return
        if(apply(target,false)) { redo=redo.dropLast(1);undo=(undo+before).takeLast(32) }
    }
    fun resetView() { pan=Offset.Zero;zoom=1f;rotation=0f }
    fun fitView() {
        val points=document.strokes.flatMap { it.points }
        if(points.isEmpty()||viewport.width==0||viewport.height==0) { resetView();return }
        val minX=points.minOf { it.x };val maxX=points.maxOf { it.x }
        val minY=points.minOf { it.y };val maxY=points.maxOf { it.y }
        val margin=48*density
        zoom=min((viewport.width-2*margin).coerceAtLeast(1f)/(maxX-minX).coerceAtLeast(40f),
            (viewport.height-2*margin).coerceAtLeast(1f)/(maxY-minY).coerceAtLeast(40f)).coerceIn(.15f,8f)
        rotation=0f
        pan=Offset(viewport.width/2f,viewport.height/2f)-Offset((minX+maxX)/2,(minY+maxY)/2)*zoom
    }
    var didFit by remember { mutableStateOf(false) }
    LaunchedEffect(viewport) {
        if(embedded && !didFit && viewport.width>0 && viewport.height>0) {
            didFit=true
            if(document.strokes.isNotEmpty()) fitView()
        }
    }
    val toolItems=listOf("pen" to "Pen","marker" to "Marker","line" to "Line","rectangle" to "Box","ellipse" to "Oval","eraser" to "Erase","pan" to "Pan")
    val colors=MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().background(colors.surface)) {
        if(!fullscreen && title != null) {
            Row(Modifier.fillMaxWidth().heightIn(min=52.dp).padding(end=4.dp),verticalAlignment=Alignment.CenterVertically) {
                if(onBack!=null) WorkspaceIconButton("back","Back to notes",enabled=!busy,onClick=onBack)
                BasicTextField(title,{ if(it.length<=250) onTitleChange(it) },singleLine=true,
                    textStyle=MaterialTheme.typography.titleLarge.copy(color=colors.onSurface),
                    cursorBrush=SolidColor(colors.primary),modifier=Modifier.weight(1f),enabled=!busy,
                    decorationBox={ inner ->
                        Box {
                            if(title.isBlank()) Text("Untitled canvas",style=MaterialTheme.typography.titleLarge,color=colors.onSurfaceVariant)
                            inner()
                        }
                    })
                WorkspaceIconButton("expand","Full screen",enabled=!busy) { onFullscreenChange(true) }
            }
            HorizontalDivider(color=colors.outlineVariant)
        }
        if(parsed==null) Text("This drawing could not be read. Editing is disabled to preserve its data.",color=MaterialTheme.colorScheme.error,modifier=Modifier.padding(8.dp))
        if(error.isNotEmpty()) Text(error,color=MaterialTheme.colorScheme.error,modifier=Modifier.padding(8.dp))
        Row(Modifier.weight(1f).fillMaxWidth()) {
            @Composable fun Rail() {
                Surface(Modifier.width(56.dp).fillMaxHeight(),color=colors.surfaceContainer) {
                    Column(Modifier.fillMaxSize().padding(horizontal=4.dp,vertical=4.dp),
                        horizontalAlignment=Alignment.CenterHorizontally) {
                        if(fullscreen) RailButton("exit","Exit",false,true,"Exit full screen") { onFullscreenChange(false) }
                        RailButton("collapse","Hide",false,true,"Collapse toolbar") { collapsed=true }
                        HorizontalDivider(Modifier.padding(vertical=3.dp),color=colors.outlineVariant)
                        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),horizontalAlignment=Alignment.CenterHorizontally) {
                            toolItems.forEach { (key,label) ->
                                RailButton(key,label,tool==key,editable) { tool=key }
                            }
                            HorizontalDivider(Modifier.padding(vertical=3.dp),color=colors.outlineVariant)
                            ColorRailButton(color) { dialog="ink" }
                            RailButton("hand","Touch",fingerDraw,true,
                                if(fingerDraw) "Finger drawing enabled; tap for pen only" else "Pen only; tap to enable finger drawing") { fingerDraw=!fingerDraw }
                        }
                        HorizontalDivider(Modifier.padding(vertical=3.dp),color=colors.outlineVariant)
                        Box {
                            RailButton("more","More",false,true,"More drawing tools") { moreTools=true }
                            DropdownMenu(expanded=moreTools,onDismissRequest={moreTools=false}) {
                                DropdownMenuItem(text={Text("Pen settings")},leadingIcon={ToolGlyph("settings",colors.onSurfaceVariant)},
                                    enabled=editable,onClick={moreTools=false;dialog="pen"})
                                DropdownMenuItem(text={Text("Paper style")},leadingIcon={ToolGlyph("grid",colors.onSurfaceVariant)},
                                    enabled=editable,onClick={moreTools=false;dialog="paper"})
                                HorizontalDivider()
                                DropdownMenuItem(text={Text("Fit drawing")},leadingIcon={ToolGlyph("fit",colors.onSurfaceVariant)},onClick={moreTools=false;fitView()})
                                DropdownMenuItem(text={Text("Reset view")},leadingIcon={ToolGlyph("reset",colors.onSurfaceVariant)},onClick={moreTools=false;resetView()})
                                DropdownMenuItem(text={Text("Move toolbar to ${if(rightRail) "left" else "right"}")},leadingIcon={ToolGlyph("flip",colors.onSurfaceVariant)},
                                    onClick={moreTools=false;rightRail=!rightRail})
                                if(!fullscreen && onDelete!=null) {
                                    HorizontalDivider()
                                    DropdownMenuItem(text={Text("Delete note",color=colors.error)},enabled=!busy,onClick={moreTools=false;onDelete()})
                                }
                            }
                        }
                    }
                }
            }
            if(!collapsed&&!rightRail) Rail()
            Box(Modifier.weight(1f).fillMaxHeight()) {
                Canvas(Modifier.fillMaxSize().onSizeChanged { viewport=it }.pointerInput(Unit) {
                    awaitEachGesture {
                        val first=awaitFirstDown(requireUnconsumed=false)
                        if(!latestEditable) return@awaitEachGesture
                        fun world(p: Offset)=(p-pan).rotated(-rotation)/zoom
                        fun allowed(type: PointerType)=type==PointerType.Stylus || type==PointerType.Eraser || type==PointerType.Mouse || latestFinger
                        val chosen=if(first.type==PointerType.Eraser) "eraser" else latestTool
                        val options=latestOptions
                        val drawAllowed=allowed(first.type)
                        var drawing=chosen!="pan" && chosen!="eraser" && drawAllowed
                        var erasing=chosen=="eraser" && drawAllowed
                        var moving=!drawing&&!erasing
                        var primaryDown=true
                        var transformed=false
                        var lastErase=world(first.position)
                        val base=latestDoc
                        fun eraseAt(point: Offset) {
                            erased=erased+base.strokes.indices.filter { it !in erased && hitStroke(base.strokes[it],point,12f*gestureDensity/zoom) }
                        }
                        if(drawing) {
                            val pressures=if(options.pressure&&first.type==PointerType.Stylus) listOf(pressureFactor(first.pressure,options.sensitivity)) else emptyList()
                            active=DrawingStroke(if(chosen=="marker") "pen" else chosen,latestColor,listOf(world(first.position)),options.width,options.opacity,pressures)
                        } else if(erasing) eraseAt(lastErase)
                        first.consume()
                        try {
                            do {
                                val event=awaitPointerEvent()
                                val pressed=event.changes.filter { it.pressed }
                                val touchCount=pressed.count { it.type==PointerType.Touch }
                                val multi=touchCount>=2 || (pressed.size>=2 && first.type!=PointerType.Stylus && first.type!=PointerType.Eraser)
                                if(multi) {
                                    active=null;erased=emptySet();drawing=false;erasing=false;moving=false;transformed=true
                                    val before=event.calculateCentroid(useCurrent=false)
                                    if(before.x.isFinite()&&before.y.isFinite()) {
                                        val anchor=world(before)
                                        val delta=event.calculatePan()
                                        val factor=event.calculateZoom().takeIf { it.isFinite()&&it>0f } ?: 1f
                                        zoom=(zoom*factor).coerceIn(.15f,8f)
                                        rotation=(rotation+event.calculateRotation()).let { if(it.isFinite()) it%360f else 0f }
                                        pan=before+delta-(anchor*zoom).rotated(rotation)
                                    }
                                    event.changes.forEach { it.consume() }
                                } else if(!transformed&&primaryDown) {
                                    val change=event.changes.firstOrNull { it.id==first.id }
                                    if(change!=null) {
                                        if(change.pressed) {
                                            val raw=world(change.position)
                                            if(drawing) active?.let { stroke ->
                                                val last=stroke.points.last()
                                                val point=if(options.stabilize&&stroke.tool=="pen") last+(raw-last)*.65f else raw
                                                if(stroke.tool=="pen") {
                                                    if(stroke.points.size<4000&&(point-last).getDistance()>=.8f/zoom) {
                                                        val pressures=if(stroke.pressures.isNotEmpty()) stroke.pressures+pressureFactor(change.pressure,options.sensitivity) else emptyList()
                                                        active=stroke.copy(points=stroke.points+point,pressures=pressures)
                                                    }
                                                } else active=stroke.copy(points=listOf(stroke.points.first(),point))
                                            } else if(erasing) {
                                                val distance=(raw-lastErase).getDistance()
                                                val steps=ceil(distance/(8f*gestureDensity/zoom)).toInt().coerceIn(1,32)
                                                for(i in 1..steps) eraseAt(lastErase+(raw-lastErase)*(i.toFloat()/steps))
                                                lastErase=raw
                                            } else if(moving) pan+=change.position-change.previousPosition
                                        } else primaryDown=false
                                        change.consume()
                                    }
                                }
                            } while(event.changes.any { it.pressed })
                            if(latestEditable&&!transformed) {
                                if(drawing) active?.let { stroke ->
                                    // Preserve the endpoint on fast taps and keep data inside the server coordinate limits.
                                    if(stroke.points.all { abs(it.x)<=1_000_000f&&abs(it.y)<=1_000_000f })
                                        apply(latestDoc.copy(strokes=latestDoc.strokes+stroke))
                                }
                                if(erasing&&erased.isNotEmpty()&&latestDoc==base) apply(base.copy(strokes=base.strokes.filterIndexed { i,_->i !in erased }))
                            }
                        } finally { active=null;erased=emptySet() }
                    }
                }) {
                    drawRect(Color(document.paper.color))
                    clipRect {
                        fun world(p:Offset)=(p-pan).rotated(-rotation)/zoom
                        val corners=listOf(world(Offset.Zero),world(Offset(size.width,0f)),world(Offset(0f,size.height)),world(Offset(size.width,size.height)))
                        val bounds= floatArrayOf(corners.minOf { it.x },corners.minOf { it.y },corners.maxOf { it.x },corners.maxOf { it.y })
                        withTransform({translate(pan.x,pan.y);rotate(rotation,pivot=Offset.Zero);scale(zoom,zoom,pivot=Offset.Zero)}) {
                            drawPaper(document.paper,bounds,zoom)
                            document.strokes.forEachIndexed { index,stroke -> if(index !in erased) drawInk(stroke) }
                            active?.let { drawInk(it) }
                        }
                    }
                }
                if(collapsed) {
                    Surface(Modifier.align(if(rightRail) Alignment.TopEnd else Alignment.TopStart).padding(8.dp),shape=RoundedCornerShape(14.dp),shadowElevation=4.dp,
                        color=MaterialTheme.colorScheme.surfaceContainer) {
                        Row(Modifier.padding(3.dp),verticalAlignment=Alignment.CenterVertically) {
                            RailButton("tools","",false,true,"Show toolbar",Modifier.width(48.dp)) { collapsed=false }
                            if(fullscreen) RailButton("exit","",false,true,"Exit full screen",Modifier.width(48.dp)) { onFullscreenChange(false) }
                        }
                    }
                }
            }
            if(!collapsed&&rightRail) Rail()
        }
        // Undo, redo and Save remain visible with the rail open or collapsed.
        Surface(Modifier.fillMaxWidth(),color=colors.surfaceContainer) {
            Column {
                HorizontalDivider(color=colors.outlineVariant)
                Row(Modifier.fillMaxWidth().padding(start=4.dp,end=8.dp,top=2.dp,bottom=2.dp),
                    verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                    WorkspaceIconButton("undo","Undo",enabled=undo.isNotEmpty()&&editable) { undoStroke() }
                    WorkspaceIconButton("redo","Redo",enabled=redo.isNotEmpty()&&editable) { redoStroke() }
                    Column(Modifier.weight(1f)) {
                        Text(status,style=MaterialTheme.typography.labelMedium,maxLines=1,overflow=TextOverflow.Ellipsis)
                        Text("${toolItems.firstOrNull { it.first==tool }?.second.orEmpty()} · ${(zoom*100).roundToInt()}%",
                            style=MaterialTheme.typography.labelSmall,color=colors.onSurfaceVariant,maxLines=1,overflow=TextOverflow.Ellipsis)
                    }
                    Button(onClick={
                        if(latestReadBody().isNotBlank() || apply(document)) onSave()
                    },enabled=editable,modifier=Modifier.heightIn(min=48.dp),contentPadding=PaddingValues(horizontal=14.dp)) {
                        Text(if(busy) "Saving…" else if(embedded) "Save & close" else "Save")
                    }
                }
            }
        }
    }
    if(dialog=="ink") InkDialog(color, { color=it;dialog="" }, { dialog="" })
    if(dialog=="pen") PenDialog(if(tool=="marker") "Marker" else "Pen",latestOptions,tool=="pen", { options ->
        if(tool=="marker") { markerWidth=options.width;markerOpacity=options.opacity }
        else { penWidth=options.width;penOpacity=options.opacity;pressure=options.pressure;sensitivity=options.sensitivity }
        stabilize=options.stabilize;dialog=""
    }, { dialog="" },color)
    if(dialog=="paper") PaperDialog(document.paper,CanvasPaper.fresh(darkTheme), { p ->
        if(apply(document.copy(paper=p))) dialog=""
    }, { dialog="" })
}

internal fun DrawScope.drawPaper(paper: CanvasPaper,bounds: FloatArray,zoom: Float) {
    if(paper.pattern=="none"||paper.patternOpacity<=0f) return
    // Skip tiny cells as the user zooms out; pattern stays anchored to world coordinates.
    val spacing=paper.spacing*max(1f,ceil(12f/(paper.spacing*zoom)))
    val ink=Color(paper.patternColor).copy(alpha=paper.patternOpacity)
    val left=floor(bounds[0]/spacing)*spacing;val top=floor(bounds[1]/spacing)*spacing
    val right=ceil(bounds[2]/spacing)*spacing;val bottom=ceil(bounds[3]/spacing)*spacing
    val nx=((right-left)/spacing).roundToInt().coerceIn(0,800)
    val ny=((bottom-top)/spacing).roundToInt().coerceIn(0,800)
    if(paper.pattern=="dots") {
        // Avoid pathological-sized grids on very large displays.
        if(nx.toLong()*ny>100_000) return
        for(x in 0..nx) for(y in 0..ny) drawCircle(ink,1.25f/zoom,Offset(left+x*spacing,top+y*spacing))
    } else {
        for(y in 0..ny) drawLine(ink,Offset(left,top+y*spacing),Offset(right,top+y*spacing),strokeWidth=.8f/zoom)
        if(paper.pattern=="grid") for(x in 0..nx) drawLine(ink,Offset(left+x*spacing,top),Offset(left+x*spacing,bottom),strokeWidth=.8f/zoom)
    }
}

internal fun DrawScope.drawInk(stroke: DrawingStroke) {
    val p=stroke.points;if(p.isEmpty()) return
    val base=Color(stroke.color);val ink=base.copy(alpha=base.alpha*stroke.opacity)
    val a=p.first();val b=p.last()
    val pos=Offset(min(a.x,b.x),min(a.y,b.y));val dims=Size(abs(a.x-b.x),abs(a.y-b.y))
    val outline=Stroke(width=stroke.width,cap=StrokeCap.Round,join=StrokeJoin.Round)
    when(stroke.tool) {
        "line" -> drawLine(ink,a,b,strokeWidth=stroke.width,cap=StrokeCap.Round)
        "rectangle" -> drawRect(ink,pos,dims,style=outline)
        "ellipse" -> drawOval(ink,pos,dims,style=outline)
        else -> if(p.size==1) drawCircle(ink,stroke.width*(stroke.pressures.firstOrNull()?:1f)/2,a)
        else if(stroke.pressures.size==p.size) {
            for(i in 1 until p.size) drawLine(ink,p[i-1],p[i],stroke.width*(stroke.pressures[i-1]+stroke.pressures[i])/2,cap=StrokeCap.Round)
        } else {
            val path=Path().apply { moveTo(a.x,a.y);p.drop(1).forEach { lineTo(it.x,it.y) } }
            drawPath(path,ink,style=outline)
        }
    }
}

@Composable
private fun RailButton(icon: String,label: String,selected: Boolean,enabled: Boolean,description: String=label,modifier: Modifier=Modifier.fillMaxWidth(),action: () -> Unit) {
    val colors=MaterialTheme.colorScheme
    val tint=if(selected) colors.onPrimaryContainer else colors.onSurfaceVariant
    Surface(onClick=action,enabled=enabled,modifier=modifier.height(48.dp).semantics { contentDescription=description },
        color=if(selected) colors.primaryContainer else Color.Transparent,shape=RoundedCornerShape(12.dp)) {
        Column(horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center) {
            ToolGlyph(icon,tint.copy(alpha=if(enabled) 1f else .38f))
            if(label.isNotEmpty()) Text(label,fontSize=10.sp,maxLines=1,overflow=TextOverflow.Ellipsis,color=tint.copy(alpha=if(enabled) 1f else .38f))
        }
    }
}

@Composable
private fun ColorRailButton(color: Int,action: () -> Unit) {
    Surface(onClick=action,modifier=Modifier.fillMaxWidth().height(48.dp).semantics { contentDescription="Ink color" },shape=RoundedCornerShape(12.dp),color=Color.Transparent) {
        Column(horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center) {
            Box(Modifier.size(25.dp).background(Color(color),CircleShape).border(1.dp,MaterialTheme.colorScheme.outline,CircleShape))
            Text("Ink",fontSize=10.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun ToolGlyph(name:String,tint:Color) {
    Canvas(Modifier.size(23.dp)) {
        val u=size.width/24f;fun p(x:Float,y:Float)=Offset(x*u,y*u)
        fun l(x:Float,y:Float,a:Float,b:Float,w:Float=1.8f)=drawLine(tint,p(x,y),p(a,b),w*u,cap=StrokeCap.Round)
        fun poly(points: List<Offset>) { val path=Path().apply { moveTo(points.first().x,points.first().y);points.drop(1).forEach { lineTo(it.x,it.y) } };drawPath(path,tint,style=Stroke(1.8f*u,cap=StrokeCap.Round,join=StrokeJoin.Round)) }
        fun rect(x:Float,y:Float,w:Float,h:Float) { drawRect(tint,p(x,y),Size(w*u,h*u),style=Stroke(1.8f*u)) }
        when(name) {
            "back" -> {poly(listOf(p(12f,4f),p(4f,12f),p(12f,20f)));l(4f,12f,21f,12f)}
            "search" -> {drawCircle(tint,6f*u,p(10f,10f),style=Stroke(1.8f*u));l(15f,15f,21f,21f)}
            "plus" -> {l(12f,4f,12f,20f);l(4f,12f,20f,12f)}
            "close" -> {l(5f,5f,19f,19f);l(19f,5f,5f,19f)}
            "more" -> {for(y in listOf(5f,12f,19f)) drawCircle(tint,1.7f*u,p(12f,y))}
            "check" -> poly(listOf(p(4f,12f),p(9f,17f),p(20f,6f)))
            "lock" -> {rect(5f,10f,14f,11f);drawArc(tint,180f,180f,false,p(8f,2f),Size(8*u,12*u),style=Stroke(1.8f*u));l(12f,14f,12f,17f)}
            "note" -> {poly(listOf(p(5f,3f),p(15f,3f),p(20f,8f),p(20f,21f),p(5f,21f),p(5f,3f)));poly(listOf(p(15f,3f),p(15f,8f),p(20f,8f)));l(8f,12f,17f,12f);l(8f,16f,15f,16f)}
            "archive" -> {rect(3f,3f,18f,5f);rect(5f,8f,14f,13f);l(10f,12f,14f,12f)}
            "tag" -> {poly(listOf(p(3f,3f),p(12f,3f),p(22f,13f),p(13f,22f),p(3f,12f),p(3f,3f)));drawCircle(tint,1.7f*u,p(8f,8f))}
            "pin" -> {poly(listOf(p(8f,3f),p(16f,3f),p(15f,10f),p(19f,14f),p(5f,14f),p(9f,10f),p(8f,3f)));l(12f,14f,12f,21f)}
            "trash" -> {l(4f,6f,20f,6f);l(9f,3f,15f,3f);poly(listOf(p(6f,6f),p(7f,21f),p(17f,21f),p(18f,6f)));l(10f,10f,10f,18f);l(14f,10f,14f,18f)}
            "task" -> {rect(3f,3f,18f,18f);poly(listOf(p(6f,12f),p(10f,16f),p(18f,7f)))}
            "list","number" -> {for(y in listOf(5f,12f,19f)){drawCircle(tint,1.4f*u,p(4f,y));l(8f,y,21f,y)}}
            "quote" -> {for(x in listOf(4f,14f)){rect(x,5f,6f,6f);l(x+6f,11f,x+2f,18f)}}
            "divider" -> l(3f,12f,21f,12f)
            "code" -> {poly(listOf(p(8f,6f),p(2f,12f),p(8f,18f)));poly(listOf(p(16f,6f),p(22f,12f),p(16f,18f)));l(14f,4f,10f,20f)}
            "photo" -> {rect(3f,3f,18f,18f);drawCircle(tint,2f*u,p(8f,8f));poly(listOf(p(3f,18f),p(11f,10f),p(16f,15f),p(19f,12f),p(21f,14f)))}
            "link" -> {poly(listOf(p(11f,8f),p(15f,4f),p(19f,4f),p(21f,7f),p(21f,10f),p(17f,14f)));poly(listOf(p(13f,16f),p(9f,20f),p(5f,20f),p(3f,17f),p(3f,14f),p(7f,10f)));l(9f,15f,15f,9f)}
            "pen" -> {poly(listOf(p(5f,19f),p(7f,13f),p(17f,3f),p(21f,7f),p(11f,17f),p(5f,19f)));l(15f,5f,19f,9f)}
            "marker" -> {poly(listOf(p(4f,18f),p(7f,11f),p(16f,2f),p(22f,8f),p(13f,17f),p(4f,18f)));l(3f,22f,15f,22f,3f)}
            "line" -> l(4f,20f,20f,4f)
            "rectangle" -> rect(4f,5f,16f,14f)
            "ellipse" -> drawOval(tint,p(3f,5f),Size(18*u,14*u),style=Stroke(1.8f*u))
            "eraser" -> {poly(listOf(p(3f,14f),p(12f,4f),p(21f,12f),p(14f,20f),p(9f,20f),p(3f,14f)));l(8f,10f,17f,18f);l(14f,20f,22f,20f)}
            "pan" -> {l(12f,2f,12f,22f);l(2f,12f,22f,12f);poly(listOf(p(8f,6f),p(12f,2f),p(16f,6f)));poly(listOf(p(8f,18f),p(12f,22f),p(16f,18f)));poly(listOf(p(6f,8f),p(2f,12f),p(6f,16f)));poly(listOf(p(18f,8f),p(22f,12f),p(18f,16f)))}
            "gear" -> {drawCircle(tint,7f*u,p(12f,12f),style=Stroke(1.8f*u));drawCircle(tint,2.5f*u,p(12f,12f),style=Stroke(1.8f*u));for(i in 0..7){val angle=i*PI/4;val x=cos(angle).toFloat();val y=sin(angle).toFloat();l(12f+7f*x,12f+7f*y,12f+10f*x,12f+10f*y,2.8f)}}
            "settings" -> {for(y in listOf(5f,12f,19f))l(3f,y,21f,y);for((x,y) in listOf(8f to 5f,16f to 12f,10f to 19f))drawCircle(tint,2.8f*u,p(x,y))}
            "grid" -> {rect(3f,3f,18f,18f);for(n in listOf(9f,15f)){l(n,3f,n,21f);l(3f,n,21f,n)}}
            "hand" -> {poly(listOf(p(8f,13f),p(8f,4f),p(11f,4f),p(11f,11f),p(13f,7f),p(16f,8f),p(19f,11f),p(19f,17f),p(15f,21f),p(10f,21f),p(4f,13f),p(6f,11f),p(8f,13f)))}
            "fit","expand","exit" -> {
                val outward=name!="exit"
                val a=if(outward) 3f else 9f;val b=24f-a;val c=if(outward) 9f else 3f;val d=24f-c
                poly(listOf(p(a,c),p(a,a),p(c,a)));poly(listOf(p(b,c),p(b,a),p(d,a)));poly(listOf(p(a,d),p(a,b),p(c,b)));poly(listOf(p(b,d),p(b,b),p(d,b)))
                if(name=="fit")rect(9f,9f,6f,6f)
            }
            "reset" -> {drawArc(tint,45f,290f,false,p(4f,4f),Size(16*u,16*u),style=Stroke(1.8f*u,cap=StrokeCap.Round));poly(listOf(p(4f,4f),p(4f,10f),p(10f,10f)))}
            "flip" -> {l(3f,8f,21f,8f);poly(listOf(p(17f,4f),p(21f,8f),p(17f,12f)));l(21f,16f,3f,16f);poly(listOf(p(7f,12f),p(3f,16f),p(7f,20f)))}
            "undo","redo" -> {if(name=="undo"){poly(listOf(p(10f,5f),p(4f,11f),p(10f,17f)));poly(listOf(p(4f,11f),p(16f,11f),p(20f,15f),p(20f,20f)))}else{poly(listOf(p(14f,5f),p(20f,11f),p(14f,17f)));poly(listOf(p(20f,11f),p(8f,11f),p(4f,15f),p(4f,20f)))}}
            "save" -> {poly(listOf(p(4f,3f),p(17f,3f),p(21f,7f),p(21f,21f),p(3f,21f),p(3f,3f),p(4f,3f)));rect(8f,3f,8f,6f);rect(7f,13f,10f,8f)}
            "collapse" -> {rect(3f,4f,18f,16f);l(8f,4f,8f,20f);poly(listOf(p(16f,8f),p(12f,12f),p(16f,16f)))}
            else -> {rect(3f,4f,18f,16f);l(8f,4f,8f,20f);l(12f,8f,18f,8f);l(12f,12f,18f,12f);l(12f,16f,18f,16f)}
        }
    }
}

@Composable
private fun Swatches(colors:List<Int>,selected:Int,onSelect:(Int)->Unit) {
    Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
        for(row in colors.chunked(4)) Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
            row.forEach { value ->
                val outline=if(value==selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                Box(Modifier.size(46.dp).semantics { contentDescription="Color "+String.format("#%06X",value and 0xffffff) }
                    .clickable { onSelect(value) }.padding(3.dp).border(if(value==selected) 3.dp else 1.dp,outline,CircleShape)
                    .padding(4.dp).background(Color(value),CircleShape))
            }
        }
    }
}

@Composable
private fun InkDialog(initial:Int,onApply:(Int)->Unit,onDismiss:()->Unit) {
    var color by remember { mutableStateOf(initial) }
    val initialHsv=remember { FloatArray(3).also { android.graphics.Color.colorToHSV(initial,it) } }
    var hue by remember { mutableStateOf(initialHsv[0]) };var sat by remember { mutableStateOf(initialHsv[1]) };var value by remember { mutableStateOf(initialHsv[2]) }
    var hex by remember { mutableStateOf(String.format("%06X",initial and 0xffffff)) }
    fun choose(c:Int) { color=c;hex=String.format("%06X",c and 0xffffff);val hsv=FloatArray(3);android.graphics.Color.colorToHSV(c,hsv);hue=hsv[0];sat=hsv[1];value=hsv[2] }
    fun spectrum(h:Float,s:Float,v:Float) { hue=h;sat=s;value=v;color=Color.hsv(h.coerceIn(0f,359.99f),s,v).toArgb();hex=String.format("%06X",color and 0xffffff) }
    AlertDialog(onDismissRequest=onDismiss,title={ Text("Ink color") },text={
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
            Swatches(inkColors,color,::choose)
            Box(Modifier.fillMaxWidth().height(44.dp).background(Color(color),RoundedCornerShape(9.dp)).border(1.dp,MaterialTheme.colorScheme.outline,RoundedCornerShape(9.dp)))
            OutlinedTextField(hex,{ input -> val clean=input.removePrefix("#").filter { it.isDigit()||it.lowercaseChar() in 'a'..'f' }.take(6);hex=clean;if(clean.length==6) clean.toIntOrNull(16)?.let { choose(it or 0xff000000.toInt()) } },label={Text("Hex color")},singleLine=true)
            Text("Hue",style=MaterialTheme.typography.labelMedium);Slider(hue,{spectrum(it,sat,value)},valueRange=0f..360f)
            Text("Saturation",style=MaterialTheme.typography.labelMedium);Slider(sat,{spectrum(hue,it,value)})
            Text("Brightness",style=MaterialTheme.typography.labelMedium);Slider(value,{spectrum(hue,sat,it)})
        }
    },dismissButton={TextButton(onClick=onDismiss){Text("Cancel")}},confirmButton={TextButton(onClick={onApply(color)},enabled=hex.length==6){Text("Apply")}})
}

@Composable
private fun LabeledSlider(label:String,value:Float,range:ClosedFloatingPointRange<Float>,display:String,onChange:(Float)->Unit) {
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) { Text(label);Text(display,color=MaterialTheme.colorScheme.primary) }
    Slider(value,onChange,valueRange=range)
}
@Composable
private fun ToggleRow(label:String,checked:Boolean,onChange:(Boolean)->Unit) {
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween) { Text(label,Modifier.weight(1f));Switch(checked,onChange) }
}
@Composable
private fun PenDialog(name:String,initial:PenOptions,pressureAvailable:Boolean,onApply:(PenOptions)->Unit,onDismiss:()->Unit,ink:Int) {
    var options by remember { mutableStateOf(initial) }
    AlertDialog(onDismissRequest=onDismiss,title={Text("$name settings")},text={
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Canvas(Modifier.fillMaxWidth().height(56.dp).background(MaterialTheme.colorScheme.surfaceVariant,RoundedCornerShape(12.dp))) {
                val p=Path().apply {moveTo(size.width*.08f,size.height*.65f);cubicTo(size.width*.35f,size.height*.05f,size.width*.6f,size.height*.95f,size.width*.92f,size.height*.35f)}
                drawPath(p,Color(ink).copy(alpha=options.opacity),style=Stroke(options.width.coerceAtMost(42f),cap=StrokeCap.Round))
            }
            LabeledSlider("Width",options.width,.5f..80f,"%.1f".format(options.width)){options=options.copy(width=it)}
            LabeledSlider("Opacity",options.opacity,.05f..1f,"${(options.opacity*100).roundToInt()}%"){options=options.copy(opacity=it)}
            if(pressureAvailable) {
                ToggleRow("Stylus pressure",options.pressure){options=options.copy(pressure=it)}
                if(options.pressure) LabeledSlider("Sensitivity",options.sensitivity,0f..1f,"${(options.sensitivity*100).roundToInt()}%"){options=options.copy(sensitivity=it)}
            }
            ToggleRow("Smooth strokes",options.stabilize){options=options.copy(stabilize=it)}
        }
    },dismissButton={TextButton(onClick=onDismiss){Text("Cancel")}},confirmButton={TextButton(onClick={onApply(options)}){Text("Apply")}})
}
@Composable
private fun PaperDialog(initial:CanvasPaper,themePaper:CanvasPaper,onApply:(CanvasPaper)->Unit,onDismiss:()->Unit) {
    var paper by remember { mutableStateOf(initial) }
    AlertDialog(onDismissRequest=onDismiss,title={Text("Canvas paper")},text={
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Canvas(Modifier.fillMaxWidth().height(80.dp).background(Color(paper.color),RoundedCornerShape(9.dp)).border(1.dp,MaterialTheme.colorScheme.outlineVariant,RoundedCornerShape(9.dp))) {
                drawPaper(paper,floatArrayOf(0f,0f,size.width,size.height),1f)
            }
            Text("Pattern",style=MaterialTheme.typography.labelLarge)
            listOf(listOf("none","lines"),listOf("dots","grid")).forEach { row ->
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    row.forEach { pattern -> FilterChip(selected=paper.pattern==pattern,onClick={paper=paper.copy(pattern=pattern)},label={Text(pattern.replaceFirstChar{it.uppercase()})},modifier=Modifier.weight(1f)) }
                }
            }
            if(paper.pattern!="none") {
                LabeledSlider("Spacing",paper.spacing,12f..200f,paper.spacing.roundToInt().toString()){paper=paper.copy(spacing=it)}
                LabeledSlider("Pattern opacity",paper.patternOpacity,0f..1f,"${(paper.patternOpacity*100).roundToInt()}%"){paper=paper.copy(patternOpacity=it)}
                Text("Pattern color",style=MaterialTheme.typography.labelLarge)
                Swatches(listOf(0xFFCDD7D0,0xFF68766E,0xFF5674B9,0xFF269D91).map{it.toInt()},paper.patternColor){paper=paper.copy(patternColor=it)}
            }
            Text("Paper color",style=MaterialTheme.typography.labelLarge)
            Swatches(listOf(themePaper.color,0xFF202925.toInt(),0xFFFDFDF9.toInt(),0xFFF2E8D5.toInt()).distinct(),paper.color) {
                paper=paper.copy(color=it,patternColor=if(Color(it).luminance()<.3f) 0xFFD0DDD5.toInt() else 0xFF68766E.toInt())
            }
            TextButton(onClick={paper=themePaper}){Text("Reset paper style")}
        }
    },dismissButton={TextButton(onClick=onDismiss){Text("Cancel")}},confirmButton={TextButton(onClick={onApply(paper)}){Text("Apply")}})
}
