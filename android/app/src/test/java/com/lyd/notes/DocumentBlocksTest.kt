package com.lyd.notes

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.*
import org.junit.Test

class DocumentBlocksTest {
    @Test fun shortcutProducesAnEditableEmptyBlock() {
        val body = markdownShortcut(TextFieldValue("```", TextRange(3)), TextFieldValue("``` ", TextRange(4)))
        val blocks = documentBlocks(body.text)
        assertEquals(3, blocks.size)
        val code = blocks[1] as DocumentBlock.Code
        assertEquals("", body.text.substring(code.contentStart, code.contentEnd))
        assertEquals(1, blockAt(blocks, body.selection.start))
    }

    @Test fun multipleFencesKeepAllSourceRanges() {
        val raw = "# Heading\n\n```gcode\nG90 ; home\nG28\n```\n\nAfter\n~~~python\nprint('hi')\n~~~\nEnd"
        val blocks = documentBlocks(raw)
        assertEquals(5, blocks.size)
        assertEquals(raw, blocks.joinToString("") { raw.substring(it.start, it.end) })
        val code = blocks[1] as DocumentBlock.Code
        assertEquals("gcode", code.language)
        assertEquals("G90 ; home\nG28", raw.substring(code.contentStart, code.contentEnd))
        val python = blocks[3] as DocumentBlock.Code
        assertEquals("python", python.language)
        assertEquals("print('hi')", raw.substring(python.contentStart, python.contentEnd))
    }

    @Test fun editsKeepCodeAndSurroundingProse() {
        val original = TextFieldValue("Before\n```bash\necho hi\n```\nAfter")
        val code = documentBlocks(original.text).filterIsInstance<DocumentBlock.Code>().single()
        val edited = replaceCode(original, code, TextFieldValue("echo hello\n  pwd", TextRange(15)))
        assertEquals("Before\n```bash\necho hello\n  pwd\n```\nAfter", edited.text)
        val updated = documentBlocks(edited.text).filterIsInstance<DocumentBlock.Code>().single()
        val lang = setCodeLanguage(edited, updated, "gcode")
        assertTrue(lang.text.contains("```gcode\n"))
        assertTrue(lang.text.endsWith("\nAfter"))
    }

    @Test fun pastedFencesRemainInsideCode() {
        val body = insertCodeBlock(TextFieldValue("Hi", TextRange(2)))
        val code = documentBlocks(body.text).filterIsInstance<DocumentBlock.Code>().single()
        val rawCode = "foo\n```\nbar"
        val changed = replaceCode(body, code, TextFieldValue(rawCode, TextRange(rawCode.length)))
        val block = documentBlocks(changed.text).filterIsInstance<DocumentBlock.Code>().single()
        assertEquals("````", block.marker)
        assertEquals(rawCode, changed.text.substring(block.contentStart, block.contentEnd))
        assertTrue(changed.text.startsWith("Hi\n\n"))
    }

    @Test fun exitAddsParagraphWithoutChangingCode() {
        val original = TextFieldValue("```\nhello\n```")
        val block = documentBlocks(original.text).filterIsInstance<DocumentBlock.Code>().single()
        val result = exitCodeBlock(original, block)
        assertEquals(original.text + "\n\n", result.text)
        assertEquals(result.text.length, result.selection.start)
        assertEquals(2, blockAt(documentBlocks(result.text), result.selection.start))
    }

    @Test fun indentSelectionDoesNotReplaceCode() {
        val code = TextFieldValue("one\ntwo\nthree", TextRange(1,7))
        val indented = indentCode(code, 2)
        assertEquals("  one\n  two\nthree", indented.text)
        assertEquals(TextRange(3,11), indented.selection)
    }

    @Test fun incompleteFenceStaysInSource() {
        val raw = "Before\n```sh\nunfinished"
        assertEquals(listOf(DocumentBlock.Prose(0, raw.length)), documentBlocks(raw))
    }

    @Test fun adjacentAndCrLfBlocksPreserveBytes() {
        val raw = "  ```\r\n```\r\n~~~gcode\r\n  G28\r\n~~~"
        val blocks = documentBlocks(raw)
        assertEquals(raw, blocks.joinToString("") { raw.substring(it.start, it.end) })
        val code = blocks.filterIsInstance<DocumentBlock.Code>()
        assertEquals(2, code.size)
        assertEquals("", raw.substring(code[0].contentStart, code[0].contentEnd))
        assertEquals("  G28", raw.substring(code[1].contentStart, code[1].contentEnd))
    }
}
