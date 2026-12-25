package com.lyd.notes

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.*
import org.junit.Test

class CanvasDocumentTest {
    @Test fun legacyStrokesKeepOriginalStyle() {
        val old=readCanvas("""{"strokes":[{"tool":"line","color":-16777216,"points":[[0,0],[40,30]]}]}""")!!
        assertEquals(CanvasPaper(),old.paper)
        assertEquals(3f,old.strokes.single().width,0f)
        assertEquals(1f,old.strokes.single().opacity,0f)
        assertTrue(old.strokes.single().pressures.isEmpty())
        assertEquals(old,readCanvas(writeCanvas(old)))
    }

    @Test fun paperAndPressureRoundTripThroughMarkdownNoteBody() {
        val doc=CanvasDocument(listOf(DrawingStroke("pen",0xFF345678.toInt(),listOf(Offset(1.5f,2f),Offset(18f,9f)),
            7.5f,.35f,listOf(.5f,1.15f))),CanvasPaper.fresh(true).copy(pattern="dots",spacing=64f,patternOpacity=.4f))
        assertEquals(doc,readCanvas(writeCanvas(doc)))
    }

    @Test fun rejectsMalformedBrushAndPressureWithoutDroppingDrawing() {
        assertNull(readCanvas("""{"strokes":[{"tool":"pen","color":-1,"points":[[0,0]],"width":1000}]}"""))
        assertNull(readCanvas("""{"strokes":[{"tool":"pen","color":-1,"points":[[0,0],[1,1]],"pressures":[0.5]}]}"""))
        assertNull(readCanvas("""{"strokes":[],"paper":{"pattern":"unknown"}}"""))
        assertNotNull(readCanvas(""))
    }

    @Test fun eraserHitsOutlineRatherThanFilledArea() {
        val rect=DrawingStroke("rectangle",-1,listOf(Offset(0f,0f),Offset(100f,100f)),4f)
        val oval=rect.copy(tool="ellipse")
        assertTrue(hitStroke(rect,Offset(50f,3f),2f))
        assertFalse(hitStroke(rect,Offset(50f,50f),2f))
        assertTrue(hitStroke(oval,Offset(50f,0f),3f))
        assertFalse(hitStroke(oval,Offset(50f,50f),3f))
        val line=rect.copy(tool="line")
        assertTrue(hitStroke(line,Offset(51f,52f),1f))
        assertFalse(hitStroke(line,Offset(70f,20f),3f))
    }

    @Test fun pressureAndRotationStayBounded() {
        assertTrue(pressureFactor(.8f,.9f)>pressureFactor(.1f,.9f))
        assertTrue(pressureFactor(Float.NaN,1f).isFinite())
        assertEquals(Offset(0f,10f).x,Offset(10f,0f).rotated(90f).x,.001f)
        assertEquals(10f,Offset(10f,0f).rotated(90f).y,.001f)
    }
}
