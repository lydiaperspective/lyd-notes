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

    @Test fun headingIsStyledWithoutVisibleMarker() {
        val result = MarkdownVisualTransformation.filter(AnnotatedString("# Hello"))
        assertEquals("Hello", result.text.text)
        assertEquals(0, result.offsetMapping.originalToTransformed(2))
        assertEquals(2, result.offsetMapping.transformedToOriginal(0))
        assertEquals(7, result.offsetMapping.transformedToOriginal(5))
        assertTrue(result.text.spanStyles.isNotEmpty())
    }
}
