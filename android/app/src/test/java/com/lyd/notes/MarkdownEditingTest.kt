package com.lyd.notes

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.*
import org.junit.Test

class MarkdownEditingTest {
    @Test fun codeFencePlacesCursorInside() {
        val old = TextFieldValue("```", TextRange(3))
        val result = markdownShortcut(old, TextFieldValue("``` ", TextRange(4)))
        assertEquals("```\n\n```", result.text)
        assertEquals(4, result.selection.start)
    }

    @Test fun emptyHeadingClearsOnBackspace() {
        val result = markdownShortcut(TextFieldValue("# ", TextRange(2)), TextFieldValue("#", TextRange(1)))
        assertEquals("", result.text)
        assertEquals(0, result.selection.start)
    }

    @Test fun paragraphStyleReplacesExistingMarkerAtCursor() {
        val body = TextFieldValue("First\n## Heading\nLast", TextRange(12))
        val formatted = paragraphStyle(body, "# ")
        assertEquals("First\n# Heading\nLast", formatted.text)
        assertEquals(11, formatted.selection.start)
        assertEquals("First\nHeading\nLast", paragraphStyle(formatted, "").text)
    }

    @Test fun richDisplayHidesEmphasisAndRendersBullet() {
        val result = MarkdownVisualTransformation.filter(AnnotatedString("- **Bold** and _italic_"))
        assertEquals("• Bold and italic", result.text.text)
        assertTrue(result.text.spanStyles.size >= 2)
    }

    @Test fun separateLiveEditsMergeAndOverlapIsRejected() {
        assertEquals("ONE two THREE", mergeDraft("one two three","ONE two three","one two THREE"))
        assertNull(mergeDraft("one two three","ONE two three","FIRST two three"))
        assertEquals("aXYb",mergeDraft("ab","aXb","aYb"))
        assertEquals(TextRange(5),remapSelection("abc","xxabc",TextRange(3)))
    }

    @Test fun headingIsStyledWithoutVisibleMarker() {
        val result = MarkdownVisualTransformation.filter(AnnotatedString("# Hello"))
        assertEquals("Hello", result.text.text)
        assertEquals(0, result.offsetMapping.originalToTransformed(2))
        assertEquals(2, result.offsetMapping.transformedToOriginal(0))
        assertEquals(7, result.offsetMapping.transformedToOriginal(5))
        assertTrue(result.text.spanStyles.isNotEmpty())
    }
}
