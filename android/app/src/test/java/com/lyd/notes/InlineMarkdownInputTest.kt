package com.lyd.notes

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.commonmark.parser.Parser
import org.commonmark.renderer.html.HtmlRenderer
import org.junit.Assert.*
import org.junit.Test

class InlineMarkdownInputTest {
    private fun value(text: String, caret: Int) = TextFieldValue(text, TextRange(caret))
    private fun type(input: InlineMarkdownInput, old: TextFieldValue, inserted: String): TextFieldValue {
        val a = old.selection.min
        val b = old.selection.max
        return input.edit(old, value(old.text.replaceRange(a,b,inserted), a + inserted.length))
    }
    private fun html(markdown: String) = HtmlRenderer.builder().build().render(Parser.builder().build().parse(markdown))

    @Test fun enterClosesEveryPairedFormatBeforeNewline() {
        for ((open, close) in listOf("`" to "`", "**" to "**", "_" to "_", "~~" to "~~",
            "*" to "*", "__" to "__", "[" to "](https://example.com)")) {
            val old = value(open + "hello" + close, open.length + 5)
            val next = type(InlineMarkdownInput(), old, "\n")
            assertEquals(old.text + "\n", next.text)
            assertEquals(next.text.length, next.selection.start)
        }
    }

    @Test fun codeKeepsInternalSpacesAndTrailingSpaceOnEnter() {
        val input = InlineMarkdownInput()
        var state = value("`hello`", 6)
        state = type(input, state, " ")
        assertEquals("`hello `", state.text)
        assertEquals(7, state.selection.start)
        state = type(input,state,"world")
        assertEquals("`hello world`", state.text)
        state = type(input,state," ")
        state = type(input,state,"\n")
        assertEquals("`hello world `\n",state.text)
        assertEquals(state.text.length,state.selection.start)
        assertTrue(html(state.text).contains("<code>hello world </code>"))
    }

    @Test fun emphasisSpacesAreValidMarkdownAndContinueOnNextWord() {
        for (marker in listOf("**","_","~~","*","__")) {
            val input = InlineMarkdownInput()
            var state = value(marker+"hello"+marker,marker.length+5)
            state = type(input,state," ")
            assertEquals(marker+"hello"+marker+" ",state.text)
            state = type(input,state," ")
            assertEquals(marker+"hello"+marker+"  ",state.text)
            state = type(input,state,"world")
            assertEquals(marker+"hello  world"+marker,state.text)
            assertEquals(marker.length+12,state.selection.start)
            state = type(input,state," ")
            state = type(input,state,"\n")
            assertEquals(marker+"hello  world"+marker+" \n",state.text)
        }
        val input = InlineMarkdownInput()
        val bold = type(input,value("**hello**",7)," ")
        assertTrue(html(bold.text).contains("<strong>hello</strong>"))
        assertTrue(html(type(input,bold,"world").text).contains("<strong>hello world</strong>"))
    }

    @Test fun enterInsideSpanPreservesFormattedSuffix() {
        val next = type(InlineMarkdownInput(),value("Before **helloworld** after",13),"\n")
        assertEquals("Before **hell**\n**oworld** after",next.text)
        assertEquals("Before **hell**\n".length,next.selection.start)
    }

    @Test fun emptyPairEnterRemovesPlaceholder() {
        for (marker in listOf("`","**","_","~~")) {
            val state = type(InlineMarkdownInput(),value(marker+marker,marker.length),"\n")
            assertEquals("\n",state.text)
            assertEquals(1,state.selection.start)
        }
    }

    @Test fun emptyPairBackspaceClearsFormatting() {
        val input = InlineMarkdownInput()
        val state = input.edit(value("****",2),value("***",1))
        assertEquals("",state.text)
        assertEquals(0,state.selection.start)
    }

    @Test fun leadingSpacesStayOutsideEmphasisWithoutDroppingFormattingIntent() {
        val input = InlineMarkdownInput()
        val first = type(input,value("****",2)," ")
        assertEquals(" ****",first.text)
        assertEquals(3,first.selection.start)
        assertEquals(" **hello**",type(input,first,"hello").text)
    }

    @Test fun backspaceThroughParkedSpaceReturnsToFormattedCaret() {
        val input = InlineMarkdownInput()
        val parked = type(input,value("**abc**",5)," ")
        val back = input.edit(parked,value("**abc**",7))
        assertEquals("**abc**",back.text)
        assertEquals(5,back.selection.start)
        assertEquals("**abcd**",type(input,back,"d").text)
    }

    @Test fun movedCaretDoesNotAbsorbNewTypingIntoPreviousSpan() {
        val input = InlineMarkdownInput()
        val parked = type(input,value("**abc**",5)," ")
        val moved = input.edit(parked,parked.copy(selection=TextRange(0)))
        assertEquals("x**abc** ",type(input,moved,"x").text)
    }

    @Test fun composingWordAfterSpaceKeepsTheImeRangeInsideThePair() {
        val input = InlineMarkdownInput()
        val parked = type(input,value("**abc**",5)," ")
        val next = TextFieldValue(parked.text+"d",TextRange(9),TextRange(8,9))
        val result = input.edit(parked,next)
        assertEquals("**abc d**",result.text)
        assertEquals(TextRange(7),result.selection)
        assertEquals(TextRange(6,7),result.composition)
    }

    @Test fun autocorrectOnEnterKeepsClosingMarkersOnFirstLine() {
        val input = InlineMarkdownInput()
        val previous = TextFieldValue("`helo`", TextRange(5), TextRange(1,5))
        val result = input.edit(previous,value("`hello\n`",7))
        assertEquals("`hello`\n",result.text)
        assertEquals(8,result.selection.start)
    }

    @Test fun autocorrectOnSpaceKeepsEmphasisValid() {
        val input = InlineMarkdownInput()
        val previous = TextFieldValue("**helo**",TextRange(6),TextRange(2,6))
        val result = input.edit(previous,value("**hello **",8))
        assertEquals("**hello** ",result.text)
        assertEquals("**hello world**",type(input,result,"world").text)
    }

    @Test fun multilinePasteDoesNotLeaveDanglingMarkers() {
        val result = type(InlineMarkdownInput(), value("**abc**",5), "\nnext\n")
        assertEquals("**abc**\n**next**\n",result.text)
        assertEquals(result.text.length,result.selection.start)
    }

    @Test fun displayedCaretMapsBackInsideHiddenClosingMarker() {
        for (marker in listOf("`","**","_","~~")) {
            val state = value(marker+"abc"+marker,marker.length+3)
            val result = MarkdownVisualTransformation.atCaret(state.selection.start).filter(AnnotatedString(state.text))
            assertEquals("abc",result.text.text)
            assertEquals(state.selection.start,result.offsetMapping.transformedToOriginal(3))
            val empty = MarkdownVisualTransformation.atCaret(marker.length).filter(AnnotatedString(marker+marker))
            assertEquals("",empty.text.text)
            assertEquals(marker.length,empty.offsetMapping.transformedToOriginal(0))
        }
    }

    @Test fun codeContentDoesNotTriggerEmphasisShortcut() {
        val input = InlineMarkdownInput()
        val next = type(input,value("`**`",3)," ")
        assertEquals("`** `",next.text)
    }

    @Test fun nonFormattedEnterAndFenceShortcutAreUnchanged() {
        val input = InlineMarkdownInput()
        assertEquals("abc\n",type(input,value("abc",3),"\n").text)
        val state = type(input,value("```",3)," ")
        assertEquals("```\n\n```",state.text)
        assertEquals(4,state.selection.start)
    }
}
