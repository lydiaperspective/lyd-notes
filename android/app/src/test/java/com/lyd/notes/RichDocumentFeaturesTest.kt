package com.lyd.notes

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.*
import org.junit.Test

class RichDocumentFeaturesTest {
    private val id="12345678-1234-1234-1234-123456789abc"
    private val photo="![Photo](/api/photos/$id)"
    private fun value(text:String,caret:Int=text.length)=TextFieldValue(text,TextRange(caret))
    private fun enter(input: InlineMarkdownInput, old:TextFieldValue):TextFieldValue {
        val a=old.selection.min; val b=old.selection.max
        return input.edit(old,value(old.text.replaceRange(a,b,"\n"),a+1))
    }

    @Test fun everyListTypeContinuesAndEmptyItemExits() {
        val items=listOf("- Milk" to "- ","+ One" to "+ ","* One" to "* ",
            "1. First" to "2. ","9) Ninth" to "10) ","- [ ] Milk" to "- [ ] ",
            "- [x] Done" to "- [ ] ","  - [X] Nested" to "  - [ ] ","2. [x] Done" to "3. [ ] ")
        for((original,prefix) in items) {
            val input=InlineMarkdownInput()
            val next=enter(input,value(original))
            assertEquals(original+"\n"+prefix,next.text)
            assertEquals(next.text.length,next.selection.start)
            val normal=enter(input,next)
            assertEquals(original+"\n",normal.text)
            assertEquals(normal.text.length,normal.selection.start)
        }
    }

    @Test fun listEnterSplitsExistingTextAndPreservesInlineFormatting() {
        val input=InlineMarkdownInput()
        val next=enter(input,value("- **hello**",7))
        assertEquals("- **hel**\n- **lo**",next.text)
        assertEquals("- **hel**\n- ".length,next.selection.start)
        val task=enter(input,value("- [x] done",8))
        assertEquals("- [x] do\n- [ ] ne",task.text)
    }

    @Test fun listExitPreservesFollowingItemsAndPlainParagraph() {
        val input=InlineMarkdownInput()
        val raw="- First\n- \n- Last"
        val result=enter(input,value(raw,10))
        assertEquals("- First\n\n- Last",result.text)
        assertEquals(8,result.selection.start)
        assertEquals("Hello\n",enter(input,value("Hello")).text)
    }

    @Test fun codeFenceAndPlainPastedLinesAreNotContinued() {
        val input=InlineMarkdownInput()
        val raw="```\n- literal\n```"
        assertEquals("```\n- literal\n\n```",enter(input,value(raw,13)).text)
        val old=value("- abc")
        assertEquals("- abc\nfirst\nlast",input.edit(old,value("- abc\nfirst\nlast")).text)
    }

    @Test fun photoBlocksPreserveSourceAndExcludeCode() {
        val local="![Local](photos/$id.jpg)"
        val raw="Before\n$photo\nMiddle\n$local\n```\n$photo\n```\n`$photo`\nAfter"
        val blocks=documentBlocks(raw)
        assertEquals(raw,blocks.joinToString(""){raw.substring(it.start,it.end)})
        val photos=blocks.filterIsInstance<DocumentBlock.Photo>()
        assertEquals(2,photos.size)
        assertEquals(listOf(id,id),photos.map { it.id })
        assertEquals(listOf("Photo","Local"),photos.map { it.alt })
        assertEquals(1,blocks.filterIsInstance<DocumentBlock.Code>().size)
    }

    @Test fun removeHeldPhotoDoesNotRemoveOtherOccurrence() {
        val raw="Before\n$photo\nBetween\n$photo\nAfter"
        val photos=documentBlocks(raw).filterIsInstance<DocumentBlock.Photo>()
        val removed=removePhotoReference(value(raw),photos[0])!!
        assertEquals("Before\nBetween\n$photo\nAfter",removed.text)
        assertEquals(1,documentBlocks(removed.text).filterIsInstance<DocumentBlock.Photo>().size)
        assertNull(removePhotoReference(removed,photos[0]))
        val inline="Before $photo after"
        val target=documentBlocks(inline).filterIsInstance<DocumentBlock.Photo>().single()
        assertEquals("Before  after",removePhotoReference(value(inline),target)!!.text)
    }

    @Test fun tableAsBlockRoundTripsAndResizePreservesTextAndAlignment() {
        val raw="First\n| Name | Value |\n| :--- | ---: |\n| A \\| B | 23 |\nAfter"
        val blocks=documentBlocks(raw)
        assertEquals(raw,blocks.joinToString(""){raw.substring(it.start,it.end)})
        val table=blocks.filterIsInstance<DocumentBlock.Table>().single().data
        assertEquals(listOf("A | B","23"),table.cells[1])
        val resized=resizeTableColumn(value(raw),table,0,260f)
        assertEquals(raw.replace(":--- |",":"+"-".repeat(26)+" |"),resized.text)
        val newTable=documentBlocks(resized.text).filterIsInstance<DocumentBlock.Table>().single().data
        assertEquals(260f,newTable.widths[0],.001f)
        assertEquals(120f,newTable.widths[1],.001f)
        assertEquals(table.cells,newTable.cells)
        assertTrue(newTable.separators[1].endsWith(":"))
    }

    @Test fun tableCellsPreserveSpacesAndNewRowsAndColumns() {
        val raw="| A | B |\n| --- | --- |\n| X | Y |"
        val original=documentBlocks(raw).filterIsInstance<DocumentBlock.Table>().single().data
        val updated=replaceTable(value(raw),original,listOf(listOf("A","B","C"),listOf("hello ","Y",""),listOf("","","")),original.separators+"------------")
        val table=documentBlocks(updated.text).filterIsInstance<DocumentBlock.Table>().single().data
        assertEquals("hello ",table.cells[1][0])
        assertEquals(3,table.cells.size)
        assertEquals(3,table.cells[0].size)
        assertEquals(3,table.widths.size)
    }

    @Test fun linkedNoteSpansMatchVisibleLabelAndIgnorePhotosAndCode() {
        val raw="[Project](/note/$id) $photo `[Literal](/note/$id)`\n[Local](Project%20plan.md)"
        val links=noteLinks(raw)
        assertEquals(listOf("/note/$id","Project%20plan.md"),links.map{it.destination})
        assertEquals(listOf("Project","Local"),links.map{raw.substring(it.start,it.end)})
        val display=MarkdownVisualTransformation.filter(androidx.compose.ui.text.AnnotatedString(raw))
        assertEquals(0,display.offsetMapping.originalToTransformed(links.first().start))
        assertEquals(7,display.offsetMapping.originalToTransformed(links.first().end))
    }
}
