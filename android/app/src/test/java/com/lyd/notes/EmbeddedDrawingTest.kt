package com.lyd.notes

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.*
import org.junit.Test

class EmbeddedDrawingTest {
    private val id="d5c42c15-7f8a-4eec-a436-1f8db8e3ab90"
    private val drawing=writeCanvas(CanvasDocument(listOf(DrawingStroke("pen",-1,listOf(Offset(1f,2f),Offset(3f,4f))))))
    @Test fun insertsAfterLineWithoutDeletingSelectedText() {
        val body=TextFieldValue("# Keep this\nNext paragraph",TextRange(2,6))
        val result=insertDrawing(body,drawing,id)!!
        val block=drawingBlocks(result.text).single()
        assertEquals(id,block.id)
        assertEquals(drawing,block.data(result.text))
        assertTrue(result.text.startsWith("# Keep this\n"))
        assertTrue(result.text.endsWith("Next paragraph"))
        assertEquals(result.text,documentBlocks(result.text).joinToString(""){result.text.substring(it.start,it.end)})
        assertFalse(drawingSummary(result.text).contains("strokes"))
    }

    @Test fun replacesOnlyMatchingDrawingAndPreservesConcurrentProse() {
        val original=insertDrawing(TextFieldValue("Before",TextRange(6)),drawing,id)!!
        val remote=TextFieldValue("Updated remotely\n"+original.text)
        val next=writeCanvas(CanvasDocument(paper=CanvasPaper.fresh(true)))
        val changed=replaceDrawing(remote,id,drawing,next)!!
        assertTrue(changed.text.startsWith("Updated remotely\nBefore"))
        assertEquals(next,drawingBlocks(changed.text).single().data(changed.text))
        assertNull(replaceDrawing(changed,id,drawing,next))
        val removed=removeDrawing(changed,id,next)!!
        assertTrue(removed.text.startsWith("Updated remotely\nBefore"))
        assertTrue(drawingBlocks(removed.text).isEmpty())
    }

    @Test fun respectsFencesAndRejectsAmbiguousIds() {
        val code="\u0060\u0060\u0060\u0060text\n"+drawingMarkdown(id,drawing)+"\n\u0060\u0060\u0060\u0060"
        assertTrue(drawingBlocks(code).isEmpty())
        val result=insertDrawing(TextFieldValue(code,TextRange(8)),drawing,id)!!
        assertEquals(1,drawingBlocks(result.text).size)
        assertNull(insertDrawing(TextFieldValue("\u0060\u0060\u0060unfinished",TextRange(13)),drawing,id))
        val duplicate=TextFieldValue(drawingMarkdown(id,drawing)+"\n"+drawingMarkdown(id,drawing))
        assertNull(replaceDrawing(duplicate,id,drawing,drawing))
    }

    @Test fun drawingsAreAtomicInLiveMerge() {
        val base=drawingMarkdown(id,"""{"strokes":[{"tool":"pen","color":-1,"points":[[1,2],[3,4]]}]}""")
        val remote=base.replace("[1,2]","[8,2]")
        val local=base.replace("[3,4]","[3,9]")
        assertNotEquals(base,remote);assertNotEquals(base,local)
        assertNull(mergeDraft(base,remote,local))
        assertEquals("Added text\n"+local,mergeDraft(base,"Added text\n"+base,local))
    }
}
