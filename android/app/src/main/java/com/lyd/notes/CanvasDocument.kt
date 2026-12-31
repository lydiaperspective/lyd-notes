package com.lyd.notes

import androidx.compose.ui.geometry.Offset
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.*

/** Canvas coordinates and widths are in the existing document coordinate system. */
internal data class DrawingStroke(
    val tool: String,
    val color: Int,
    val points: List<Offset>,
    val width: Float = 3f,
    val opacity: Float = 1f,
    val pressures: List<Float> = emptyList()
)

internal data class CanvasPaper(
    val color: Int = 0xFFFDFDF9.toInt(),
    val pattern: String = "none",
    val spacing: Float = 48f,
    val patternColor: Int = 0xFF68766E.toInt(),
    val patternOpacity: Float = .22f
) {
    companion object {
        fun fresh(dark: Boolean) = if(dark) CanvasPaper(color=0xFF202925.toInt(), pattern="grid", patternColor=0xFFD0DDD5.toInt(), patternOpacity=.18f)
            else CanvasPaper(pattern="grid")
    }
}
internal data class CanvasDocument(val strokes: List<DrawingStroke> = emptyList(), val paper: CanvasPaper = CanvasPaper())

internal fun readCanvas(body: String, blankPaper: CanvasPaper = CanvasPaper()): CanvasDocument? = runCatching {
    if (body.isBlank()) return CanvasDocument(paper=blankPaper)
    val root=JSONObject(body)
    val values=root.getJSONArray("strokes")
    require(values.length()<=5000)
    val strokes=List(values.length()) { i ->
        val s=values.getJSONObject(i); val pts=s.getJSONArray("points")
        require(pts.length() in 1..4000)
        val points=List(pts.length()) { j ->
            pts.getJSONArray(j).let {
                require(it.length()==2)
                Offset(it.getDouble(0).toFloat(),it.getDouble(1).toFloat()).also { p ->
                    require(p.x.isFinite() && p.y.isFinite() && abs(p.x)<=1_000_000f && abs(p.y)<=1_000_000f)
                }
            }
        }
        val pressures=s.optJSONArray("pressures")?.let { a ->
            require(a.length()==points.size)
            List(a.length()) { j -> a.getDouble(j).toFloat().also { require(it.isFinite() && it in .1f..2f) } }
        } ?: emptyList()
        DrawingStroke(s.getString("tool"),s.getInt("color"),points,
            s.optDouble("width",3.0).toFloat(),s.optDouble("opacity",1.0).toFloat(),pressures).also {
            require(it.tool in listOf("pen","line","rectangle","ellipse") && it.width.isFinite() && it.width in .5f..80f &&
                it.opacity.isFinite() && it.opacity in .05f..1f)
        }
    }
    val p=root.optJSONObject("paper")
    val paper=if(p==null) CanvasPaper() else CanvasPaper(
        p.optInt("color",CanvasPaper().color),p.optString("pattern","none"),p.optDouble("spacing",48.0).toFloat(),
        p.optInt("patternColor",CanvasPaper().patternColor),p.optDouble("patternOpacity",.22).toFloat()).also {
        require(it.pattern in listOf("none","lines","dots","grid") && it.spacing.isFinite() && it.spacing in 12f..200f &&
            it.patternOpacity.isFinite() && it.patternOpacity in 0f..1f)
    }
    CanvasDocument(strokes,paper)
}.getOrNull()

internal fun writeCanvas(document: CanvasDocument): String {
    fun rounded(v: Float, scale: Int = 10) = round(v.toDouble()*scale)/scale
    return JSONObject().put("strokes",JSONArray().apply {
        document.strokes.forEach { s ->
            put(JSONObject().put("tool",s.tool).put("color",s.color).put("points",JSONArray().apply {
                s.points.forEach { p -> put(JSONArray().put(rounded(p.x)).put(rounded(p.y))) }
            }).apply {
                if(s.width!=3f) put("width",rounded(s.width))
                if(s.opacity!=1f) put("opacity",rounded(s.opacity,100))
                if(s.pressures.isNotEmpty()) put("pressures",JSONArray().apply { s.pressures.forEach { put(rounded(it,100)) } })
            })
        }
    }).put("paper",JSONObject().put("color",document.paper.color).put("pattern",document.paper.pattern)
        .put("spacing",rounded(document.paper.spacing)).put("patternColor",document.paper.patternColor)
        .put("patternOpacity",rounded(document.paper.patternOpacity,100))).toString()
}

internal fun Offset.rotated(degrees: Float): Offset {
    val angle=degrees*PI/180
    return Offset((x*cos(angle)-y*sin(angle)).toFloat(),(x*sin(angle)+y*cos(angle)).toFloat())
}

internal fun distanceToSegment(p: Offset,a: Offset,b: Offset): Float {
    val d=b-a
    val length=d.x*d.x+d.y*d.y
    if(length<=.000001f) return (p-a).getDistance()
    val v=p-a
    val t=((v.x*d.x+v.y*d.y)/length).coerceIn(0f,1f)
    return (p-(a+d*t)).getDistance()
}

internal fun strokeOutline(stroke: DrawingStroke): List<Offset> {
    val a=stroke.points.first();val b=stroke.points.last()
    return when(stroke.tool) {
        "rectangle" -> listOf(a,Offset(b.x,a.y),b,Offset(a.x,b.y),a)
        "ellipse" -> {
            val center=(a+b)/2f;val rx=abs(a.x-b.x)/2f;val ry=abs(a.y-b.y)/2f
            List(49) { i -> val angle=i*2*PI/48;Offset(center.x+(rx*cos(angle)).toFloat(),center.y+(ry*sin(angle)).toFloat()) }
        }
        "line" -> listOf(a,b)
        else -> stroke.points
    }
}

/** Whole-stroke eraser: touching a diagram's outline removes the stroke, not its interior. */
internal fun hitStroke(stroke: DrawingStroke, point: Offset, radius: Float): Boolean {
    if(stroke.points.isEmpty()) return false
    val threshold=radius+stroke.width*(stroke.pressures.maxOrNull() ?: 1f)/2
    // Reject far-away strokes before constructing an outline or scanning all points.
    val minX=stroke.points.minOf { it.x };val maxX=stroke.points.maxOf { it.x }
    val minY=stroke.points.minOf { it.y };val maxY=stroke.points.maxOf { it.y }
    if(point.x<minX-threshold || point.x>maxX+threshold || point.y<minY-threshold || point.y>maxY+threshold) return false
    val path=strokeOutline(stroke)
    if(path.size==1) return (point-path.first()).getDistance()<=threshold
    return path.zipWithNext().any { (a,b)->distanceToSegment(point,a,b)<=threshold }
}

internal fun pressureFactor(raw: Float, sensitivity: Float): Float =
    (.35f+raw.takeIf { it.isFinite() }?.coerceIn(0f,1f).orDefault(.6f)*1.3f*sensitivity.coerceIn(0f,1f)).coerceIn(.1f,2f)
private fun Float?.orDefault(value: Float) = this ?: value
